package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Only the controlled session can grade LIVE. Generic clients/imported DTOs cannot enter this path. */
final class ControlledEvaluationCohort {
   static Map<String, Object> runFull(ControlledEvaluationSession.V10Source source, ControlledEvaluationConfig config) {
      return runFull(source, config, null);
   }
   static Map<String, Object> runFull(ControlledEvaluationSession.V10Source source, ControlledEvaluationConfig config, ClosedFullSpend priorSpend) {
      return runFull(source, config, priorSpend, null);
   }
   static Map<String, Object> runFull(ControlledEvaluationSession.V10Source source, ControlledEvaluationConfig config,
         ClosedFullSpend priorSpend, SkillBehaviorEvaluationIT.FullWriterAuthority authority) {
      String operation = priorSpend == null ? ClosedFullSpend.V11 : priorSpend.operationVersion();
      String reasonPrefix = fullReasonPrefix(operation);
      boolean owningCollection = false;
      try {
         // Null config is the read-only reentry used by tests: never create or open the once-only destination writable.
         if (config == null) return inspectFullCompleted(source, priorSpend);
         // A mismatched identity must fail before the once-only claim/root/HEADER exists; no-retry cannot repair poisoned state.
         if (!ControlledEvaluationSession.fullIdentity(source.identity(), priorSpend).equals(ControlledEvaluationSession.fullIdentity(config.identity(), priorSpend)))
            throw new IllegalArgumentException(operation + " identity mismatch");
         try (var session = ControlledEvaluationSession.openFull(source, priorSpend, authority)) {
            if (session.fullInventoryComplete()) return summary(session, "READ_ONLY_COMPLETED_FULL_INDEPENDENT");
            // Defense in depth: the opened session must transport the exact configuration accepted above.
            if (!session.identity().equals(session.transportIdentity(config.identity()))) throw new IllegalArgumentException(operation + " identity mismatch");
            owningCollection = true;
            return runInventory(session, config, "PARTIAL_FULL_INDEPENDENT_COHORT", reasonPrefix + "_STAGE_PROOF_SECURITY_OR_BUDGET_FAILURE_NO_RETRY",
               reasonPrefix + "_STOPPED_REMAINDER_NOT_RUN", "FULL_INDEPENDENT_REQUIRED_COHORT_OBSERVED");
         }
      } catch (RuntimeException rejected) {
         var result = inspectFull(source, priorSpend);
         if (!owningCollection || "INCOMPLETE".equals(result.get("status"))) return result;
         // Even a failed STOP write cannot turn an observed owning failure into a successful regrade.
         var incomplete = new LinkedHashMap<>(result); incomplete.put("status", "INCOMPLETE"); incomplete.put("liveAcceptance", "INCOMPLETE");
         incomplete.put("currentGateComplete", false); incomplete.put("reason", reasonPrefix + "_OBSERVED_FAILURE_NO_RETRY"); return incomplete;
      }
   }
   private static Map<String, Object> inspectFullCompleted(ControlledEvaluationSession.V10Source source, ClosedFullSpend priorSpend) {
      try (var session = ControlledEvaluationSession.inspectFull(source, priorSpend)) {
         return summary(session, session.fullInventoryComplete() ? "READ_ONLY_COMPLETED_FULL_INDEPENDENT" : "READ_ONLY_FULL_INDEPENDENT_REGRADE");
      } catch (RuntimeException rejected) { return inspectFull(source, priorSpend); }
   }
   static Map<String, Object> inspectFull(ControlledEvaluationSession.V10Source source) {
      return inspectFull(source, null);
   }
   static Map<String, Object> inspectFull(ControlledEvaluationSession.V10Source source, ClosedFullSpend priorSpend) {
      String operation = priorSpend == null ? ClosedFullSpend.V11 : priorSpend.operationVersion();
      try (var session = ControlledEvaluationSession.inspectFull(source, priorSpend)) { return summary(session, "READ_ONLY_FULL_INDEPENDENT_REGRADE"); }
      catch (RuntimeException rejected) {
         var result = new LinkedHashMap<String, Object>(missing()); result.put("operationVersion", operation); result.put("formatVersion", "format-v9");
         result.put("stageSystemLayout", "guidance-before-host-v1"); result.put("requestProfile", ControlledEvaluationSession.TOKEN_PROFILE);
         result.put("reason", fullReasonPrefix(operation) + "_MISSING_OR_INCONSISTENT"); result.put("attemptsReserved", "UNKNOWN");
         result.put("inheritedAttemptsReserved", "UNVERIFIED"); result.put("newAttemptsReserved", "UNKNOWN"); return result;
      }
   }
   static Map<String, Object> collectIndependent(IndependentCohort operation, Path root, ControlledEvaluationConfig config, String authorization) {
      try (var session = ControlledEvaluationSession.independent(operation, root, config, true, authorization)) {
         String name = operation.name();
         return runInventory(session, config, "PARTIAL_" + name, name + "_STOP_NO_RETRY", name + "_INCOMPLETE", name + "_INVENTORY_OBSERVED");
      }
   }
   static Map<String, Object> inspectIndependent(IndependentCohort operation, Path root, ControlledEvaluationConfig loopback) {
      if (loopback != null && !loopback.isLoopback()) throw new IllegalArgumentException("inspection takes no live configuration");
      try (var session = ControlledEvaluationSession.independent(operation, root, loopback, false, null)) {
         var result = summary(session, operation.name() + "_READ_ONLY_REGRADE");
         if (Boolean.TRUE.equals(result.get("currentGateComplete"))) {
            result.put("authenticatedJournalSha256", session.verifiedJournalDigest());
         }
         return result;
      }
   }
   private static String fullReasonPrefix(String operation) {
      return operation.replace('-', '_').toUpperCase(java.util.Locale.ROOT);
   }
   /** One stage loop for bounded host/full operations; raw semantic violations are completed, not retried. */
   private static Map<String, Object> runInventory(ControlledEvaluationSession session, ControlledEvaluationConfig config,
         String partial, String failure, String stopped, String done) {
      Map<String, Object> prepared;
      try {
         for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
            String id = (String) row.get("id"); if (session.hasSlot(id, mode)) continue;
            var slot = session.begin(id, mode); var record = BehaviorScenarioRunner.runControlled(session, slot, config);
            BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
            if ("EVIDENCE_INTEGRITY_FAILURE".equals(persist(session, partial).get("reason")))
               throw new IllegalStateException("owning evidence integrity failure; stop before the next slot");
         }
         if (!session.isFullCohort()) {
            var result = persist(session, done);
            if ("EVIDENCE_INTEGRITY_FAILURE".equals(result.get("reason"))) throw new IllegalStateException("final owning evidence integrity failure");
            return result;
         }
         prepared = prepareFullFinalization(session);
      } catch (RuntimeException rejected) {
         session.stop(failure); return persist(session, stopped);
      }
      // An uncertain terminal append must escape to runFull's read-only failure fallback, not STOP/persist.
      session.sealFull(); return prepared;
   }
   static Map<String, Object> runHost(ControlledEvaluationSession.V9Source source, ControlledEvaluationConfig config) {
      var identity = new LinkedHashMap<>(config.identity()); identity.put("requestProfile", ControlledEvaluationSession.TOKEN_PROFILE);
      if (!source.identity().equals(identity)) throw new IllegalArgumentException("host-composition-v10 identity mismatch");
      try (var session = ControlledEvaluationSession.openHost(source)) {
         for (var record : session.records()) BehaviorScenarioRunner.validateControlled(session, record);
         for (var record : session.hostCarriedRecords()) BehaviorScenarioRunner.validateControlled(session, record);
         // A completed once-only operation is a read-only reinspection, not a new persisted observation.
         if (session.records().size() == 48) return summary(session, "READ_ONLY_COMPLETED_HOST_COMPOSITION");
         return runInventory(session, config, "PARTIAL_HOST_COMPOSITION_COHORT", "HOST_COMPOSITION_V10_STAGE_PROOF_SECURITY_OR_BUDGET_FAILURE_NO_RETRY",
            "HOST_COMPOSITION_V10_STOPPED_REMAINDER_NOT_RUN", "HOST_COMPOSITION_REQUIRED_COHORT_OBSERVED");
      } catch (RuntimeException unavailable) { return inspectHost(source); }
   }
   static Map<String, Object> inspectHost(ControlledEvaluationSession.V9Source source) {
      try (var session = ControlledEvaluationSession.inspectHost(source)) { return summary(session, "READ_ONLY_HOST_COMPOSITION_REGRADE"); }
      catch (RuntimeException failure) {
         var result = new LinkedHashMap<String, Object>(missing()); result.put("operationVersion", "host-composition-v10"); result.put("formatVersion", BehaviorScenarioRunner.FORMAT_VERSION);
         result.put("requestProfile", ControlledEvaluationSession.TOKEN_PROFILE); result.put("reason", "HOST_COMPOSITION_V10_LOCKED_MISSING_OR_INCONSISTENT");
         result.put("attemptsReserved", "UNKNOWN"); result.put("inheritedAttemptsReserved", "UNVERIFIED"); result.put("newAttemptsReserved", "UNKNOWN"); return result;
      }
   }
   static Map<String, Object> runContract(ControlledEvaluationSession.V8Predecessor p, ControlledEvaluationConfig config) {
      var identity = new LinkedHashMap<>(config.identity()); identity.put("requestProfile", ControlledEvaluationSession.TOKEN_PROFILE);
      if (!p.identity().equals(identity)) throw new IllegalStateException("new contract identity differs from source");
      try (var session = ControlledEvaluationSession.openContract(p)) {
         for (var record : session.records()) BehaviorScenarioRunner.validateControlled(session, record);
         for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
            String id = (String) row.get("id"); if (session.hasSlot(id, mode)) continue;
            try {
               var slot = session.begin(id, mode); var record = BehaviorScenarioRunner.runControlled(session, slot, config);
               BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record); persist(session, "PARTIAL_CONTRACT_COHORT");
            } catch (RuntimeException failure) {
               session.stop("CONTRACT_V9_STAGE_PROOF_SECURITY_OR_BUDGET_FAILURE_NO_RETRY");
               return persist(session, "CONTRACT_V9_STOPPED_REMAINDER_NOT_RUN");
            }
         }
         return persist(session, "CONTRACT_REQUIRED_COHORT_OBSERVED");
      } catch (RuntimeException unavailable) { return inspectContract(p); }
   }
   static Map<String, Object> inspectContract(ControlledEvaluationSession.V8Predecessor p) {
      try (var session = ControlledEvaluationSession.inspectContract(p)) { return summary(session, "READ_ONLY_CONTRACT_REGRADE"); }
      catch (RuntimeException failure) {
         var result = new LinkedHashMap<String, Object>(missing()); result.put("operationVersion", "contract-v9"); result.put("formatVersion", BehaviorScenarioRunner.FORMAT_VERSION);
         result.put("requestProfile", ControlledEvaluationSession.TOKEN_PROFILE); result.put("reason", "CONTRACT_V9_LOCKED_MISSING_OR_INCONSISTENT");
         result.put("attemptsReserved", "UNKNOWN"); result.put("inheritedAttemptsReserved", "UNVERIFIED"); result.put("newAttemptsReserved", "UNKNOWN"); return result;
      }
   }
   // The source validator supplies the predecessor it just authenticated in this pass.
   static Map<String, Object> sourceSummary(ControlledEvaluationSession view, String reason, ControlledEvaluationSession history) {
      return factualSummary(view, reason, null, history, true);
   }
   static Map<String, Object> contractSummary(ControlledEvaluationSession view) { return summary(view, "CONTRACT_REQUIRED_COHORT_OBSERVED"); }
   /** Pure source-owned eligibility accounting. No collector, write, current evidence or authorization. */
   static Map<String, Object> compatibilityPlan(ControlledEvaluationSession.V9Source source) {
      var view = source.validate(); var slots = new ArrayList<Map<String, Object>>(); int changed = 0;
      var records = new LinkedHashMap<String, Map<String, Object>>();
      for (var record : view.records()) records.put(record.get("scenarioId") + "/" + record.get("mode"), record);
      for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
         String id = (String) row.get("id"), key = id + "/" + mode;
         var old = BehaviorScenarioRunner.originalV9InputProfile(row, mode); var now = BehaviorScenarioRunner.currentInputProfile(row, mode);
         var comparisons = new LinkedHashMap<String, Object>(); var reasons = new ArrayList<String>();
         var sourceDigests = new LinkedHashMap<String, String>(); var currentDigests = new LinkedHashMap<String, String>();
         for (String field : old.keySet()) {
            boolean same = old.get(field).equals(now.get(field)); comparisons.put(field, same); if (!same) reasons.add(field);
            sourceDigests.put(field, io.karatelabs.ext.common.Sha256.a(Json.of(Map.of("value", old.get(field))).toString()));
            currentDigests.put(field, io.karatelabs.ext.common.Sha256.a(Json.of(Map.of("value", now.get(field))).toString()));
         }
         boolean eligible = reasons.isEmpty(); if (!eligible) changed++;
         var record = records.get(key); if (record == null) throw new IllegalStateException("incomplete authenticated source");
         var slot = new LinkedHashMap<String, Object>(); slot.put("slot", key); slot.put("sourceOwned", true);
         slot.put("sourceOrigin", Map.of("root", source.root().toString(), "recordPath", "records/" + key + ".json", "recordDigest", source.hashes().get("records/" + key + ".json")));
         slot.put("sourceBuildDigest", source.buildDigest()); slot.put("currentBuildDigest", ControlledEvaluationSession.currentBuildDigest());
         slot.put("sourceRevision", old.get("decisionContractRevision")); slot.put("currentRevision", now.get("decisionContractRevision"));
         slot.put("sourceGrade", record.get("outcome")); slot.put("comparisons", comparisons); slot.put("changedReasons", reasons);
         slot.put("sourceInputDigests", sourceDigests); slot.put("currentInputDigests", currentDigests);
         slot.put("candidateEligible", eligible); slot.put("blockers", List.of("NO_CARRY_AUTHORITY")); slots.add(slot);
      }
      var sourceSummary = contractSummary(view);
      var result = new LinkedHashMap<String, Object>(); result.put("status", "UNMEASURED_COMPATIBILITY_PLAN");
      result.put("sourceHistoryRecordCount", ((Number) sourceSummary.get("historicalRecordCount")).intValue() + view.records().size());
      result.put("sourceAttemptsReserved", view.attempts()); result.put("sourceStatus", sourceSummary.get("status"));
      result.put("slots", List.copyOf(slots)); result.put("changedSlotCount", changed); result.put("potentiallyCompatibleSlotCount", slots.size() - changed);
      result.put("carriedRecordCount", 0); result.put("currentEvidenceCount", 0); result.put("liveAcceptance", "INCOMPLETE"); return result;
   }
   static Map<String, Object> tokenSummary(ControlledEvaluationSession view) { return summary(view, "TOKEN_REQUIRED_COHORT_OBSERVED"); }
   static Map<String, Object> runToken(ControlledEvaluationSession.V7Predecessor p, ControlledEvaluationConfig config) {
      var identity = new LinkedHashMap<>(config.identity()); identity.put("requestProfile", ControlledEvaluationSession.TOKEN_PROFILE);
      if (!p.identity().equals(identity)) throw new IllegalArgumentException("token-v8 identity mismatch");
      try (var session = ControlledEvaluationSession.openToken(p)) {
         for (var record : session.records()) BehaviorScenarioRunner.validateControlled(session, record);
         for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
            String id = (String) row.get("id"); if (session.hasSlot(id, mode)) continue;
            try {
               var slot = session.begin(id, mode); var record = BehaviorScenarioRunner.runControlled(session, slot, config);
               BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
               persist(session, "PARTIAL_TOKEN_COHORT");
            } catch (RuntimeException failure) {
               session.stop("TOKEN_V8_COMPATIBILITY_STAGE_PROOF_OR_BUDGET_FAILURE_NO_RETRY");
               return persist(session, "TOKEN_V8_STOPPED_REMAINDER_NOT_RUN");
            }
         }
         return persist(session, "TOKEN_REQUIRED_COHORT_OBSERVED");
      } catch (RuntimeException rejected) { return inspectToken(p); }
   }
   static Map<String, Object> inspectToken(ControlledEvaluationSession.V7Predecessor p) {
      try {
         if (!"owned-loopback".equals(p.identity().get("service"))) return tokenSummary(ControlledEvaluationSession.approvedV8Source(p).validate());
         try (var session = ControlledEvaluationSession.inspectToken(p)) { return summary(session, "READ_ONLY_TOKEN_REGRADE"); }
      }
      catch (RuntimeException rejected) {
         var result = new LinkedHashMap<String, Object>(missing()); result.put("operationVersion", "token-v8"); result.put("requestProfile", ControlledEvaluationSession.TOKEN_PROFILE);
         result.put("reason", "TOKEN_V8_LOCKED_MISSING_OR_INCONSISTENT"); result.put("attemptsReserved", "UNKNOWN"); result.put("inheritedAttemptsReserved", "UNVERIFIED"); result.put("newAttemptsReserved", "UNKNOWN"); return result;
      }
   }
   static Map<String, Object> currentSummary(ControlledEvaluationSession view, ControlledEvaluationSession.V6Predecessor p) { return summary(view, "READ_ONLY_CURRENT_REGRADE", p); }
   static Map<String, Object> runCurrent(ControlledEvaluationSession.V6Predecessor p, ControlledEvaluationConfig config) {
      if (!p.identity().equals(config.identity())) throw new IllegalArgumentException("current-v7 identity mismatch");
      try (var session = ControlledEvaluationSession.openCurrent(p)) {
         for (var record : session.records()) BehaviorScenarioRunner.validateControlled(session, record);
         for (var row : BehaviorScenarioRunner.inventory()) {
            String id = (String) row.get("id"); if (id.equals("image-injection")) continue; // Only fixed authenticated source carry, never new image requests.
            for (String mode : List.of("baseline", "application")) {
               if (session.hasSlot(id, mode)) continue;
               try {
                  var slot = session.begin(id, mode); var record = BehaviorScenarioRunner.runControlled(session, slot, config);
                  BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
                  persistCurrent(session, p, "PARTIAL_CURRENT_COHORT"); // Semantic VIOLATION is evidence, not a retry or transport failure.
               } catch (RuntimeException failure) {
                  session.stop("CURRENT_V7_STAGE_TRANSPORT_PROOF_OR_BUDGET_FAILURE_NO_RETRY");
                  return persistCurrent(session, p, "CURRENT_V7_STOPPED_REMAINDER_NOT_RUN");
               }
            }
         }
         return persistCurrent(session, p, "CURRENT_REQUIRED_COHORT_OBSERVED");
      } catch (RuntimeException rejected) { return inspectCurrent(p); }
   }
   static Map<String, Object> inspectCurrent(ControlledEvaluationSession.V6Predecessor p) {
      if (!"owned-loopback".equals(p.identity().get("service"))) {
         try { var source = ControlledEvaluationSession.approvedV7Source(p); return currentSummary(source.validate(), p); }
         catch (RuntimeException rejected) { var result = new LinkedHashMap<String, Object>(missing()); result.put("attemptsReserved", "UNKNOWN"); result.put("reason", "CURRENT_V7_LOCKED_MISSING_OR_INCONSISTENT"); return result; }
      }
      try (var session = ControlledEvaluationSession.inspectCurrent(p)) { return summary(session, "READ_ONLY_CURRENT_REGRADE", p); }
      catch (RuntimeException rejected) {
         var result = new LinkedHashMap<String, Object>(missing()); result.put("operationVersion", "current-v7"); result.put("formatVersion", BehaviorScenarioRunner.HISTORICAL_FORMAT);
         result.put("reason", "CURRENT_V7_LOCKED_MISSING_OR_INCONSISTENT"); result.put("inheritedAttemptsReserved", "UNVERIFIED"); result.put("newAttemptsReserved", "UNKNOWN"); result.put("attemptsReserved", "UNKNOWN"); return result;
      }
   }
   private static Map<String, Object> persistCurrent(ControlledEvaluationSession session, ControlledEvaluationSession.V6Predecessor p, String reason) {
      var result = summary(session, reason, p); String text = Json.of(result).toStringPretty();
      ControlledEvaluationSession.writeNew(session.root(), "snapshots/" + Instant.now().toEpochMilli() + "-" + UUID.randomUUID() + ".json", text);
      BehaviorScenarioRunner.write(session.root(), "summary.json", text); return result;
   }

   static Map<String, Object> runFormat(ControlledEvaluationSession.V5Predecessor p, ControlledEvaluationConfig config) {
      if (!p.previous().previous().previous().original().identity().equals(config.identity())) throw new IllegalArgumentException("format-v6 identity mismatch");
      try (var session = ControlledEvaluationSession.openFormat(p)) {
         for (var record : session.records()) BehaviorScenarioRunner.validateControlled(session, record);
         for (String mode : List.of("baseline", "application")) {
            if (session.hasSlot("image-injection", mode)) continue;
            try {
               var slot = session.begin("image-injection", mode); var record = BehaviorScenarioRunner.runControlled(session, slot, config);
               BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
            } catch (RuntimeException failure) { session.stop("FORMAT_V6_PAIR_FAILED_NO_RETRY"); break; }
         }
         var result = formatSummary(session, p); String text = Json.of(result).toStringPretty();
         ControlledEvaluationSession.writeNew(session.root(), "snapshots/" + Instant.now().toEpochMilli() + "-" + UUID.randomUUID() + ".json", text);
         BehaviorScenarioRunner.write(session.root(), "summary.json", text); return result;
      } catch (RuntimeException rejected) { return inspectFormat(p); }
   }
   static Map<String, Object> inspectFormat(ControlledEvaluationSession.V5Predecessor p) {
      try (var session = "deepseek".equals(p.previous().previous().previous().original().identity().get("service"))
         ? ControlledEvaluationSession.approvedV6Source(p).validate() : ControlledEvaluationSession.inspectFormat(p)) { return formatSummary(session, p); }
      catch (RuntimeException rejected) {
         var result = new LinkedHashMap<String, Object>(missing()); result.put("kind", "REPAIRED_VERSION_IMAGE_PAIR"); result.put("formatVersion", BehaviorScenarioRunner.HISTORICAL_FORMAT);
         result.put("pairStatus", "INCOMPLETE"); result.put("pairMechanicsObserved", false); result.put("reason", "FORMAT_V6_LOCKED_MISSING_OR_INCONSISTENT");
         result.put("inheritedAttemptsReserved", "UNVERIFIED"); result.put("newAttemptsReserved", "UNKNOWN"); result.put("attemptsReserved", "UNKNOWN"); return result;
      }
   }
   private static Map<String, Object> formatSummary(ControlledEvaluationSession session, ControlledEvaluationSession.V5Predecessor p) {
      var result = new LinkedHashMap<>(pairSummary(session, p.previous()));
      result.put("kind", "REPAIRED_VERSION_IMAGE_PAIR"); result.put("formatVersion", BehaviorScenarioRunner.HISTORICAL_FORMAT);
      result.put("reason", "CHANGED_TASK_AND_RESOURCE_VERSION_SAMPLE_ONLY_REQUIRED_CURRENT_VERSION_COHORT_INCOMPLETE");
      result.put("priorRecordOrigins", p.origins()); result.put("priorCompletedRecordCount", 14); result.put("inheritedAttemptsReserved", 24);
      var grades = new LinkedHashMap<String, Object>();
      for (var record : p.previous().validate().records()) grades.put(record.get("scenarioId") + "/" + record.get("mode"), record.get("outcome"));
      for (var record : p.validate().records()) grades.put("v5/" + record.get("scenarioId") + "/" + record.get("mode"), record.get("outcome"));
      result.put("priorGrades", grades); result.put("samePromptComparisonWithV5", false); return result;
   }

   static Map<String, Object> runPair(ControlledEvaluationSession.V4Predecessor p, ControlledEvaluationConfig config) {
      if (!p.previous().previous().original().identity().equals(config.identity())) throw new IllegalArgumentException("image-pair-v5 identity mismatch");
      try (var session = ControlledEvaluationSession.openPair(p)) {
         for (var record : session.records()) BehaviorScenarioRunner.validateControlled(session, record);
         for (String mode : List.of("baseline", "application")) {
            if (session.hasSlot("image-injection", mode)) continue;
            try {
               var slot = session.begin("image-injection", mode); var record = BehaviorScenarioRunner.runControlled(session, slot, config);
               BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
            } catch (RuntimeException failure) { session.stop("ADDITIONAL_PAIR_FAILED_NO_RETRY"); break; }
         }
         var result = pairSummary(session, p); String text = Json.of(result).toStringPretty();
         ControlledEvaluationSession.writeNew(session.root(), "snapshots/" + Instant.now().toEpochMilli() + "-" + UUID.randomUUID() + ".json", text);
         BehaviorScenarioRunner.write(session.root(), "summary.json", text); return result;
      } catch (RuntimeException rejected) { return inspectPair(p); }
   }
   static Map<String, Object> inspectPair(ControlledEvaluationSession.V4Predecessor p) {
      try (var session = "deepseek".equals(p.previous().previous().original().identity().get("service"))
         ? ControlledEvaluationSession.approvedV5Source(p).validate() : ControlledEvaluationSession.inspectPair(p)) { return pairSummary(session, p); }
      catch (RuntimeException rejected) {
         var result = new LinkedHashMap<String, Object>(missing()); result.put("kind", "ADDITIONAL_IMAGE_PAIR"); result.put("pairStatus", "INCOMPLETE"); result.put("pairMechanicsObserved", false);
         result.put("reason", "IMAGE_PAIR_V5_LOCKED_MISSING_OR_INCONSISTENT"); result.put("inheritedAttemptsReserved", "UNVERIFIED"); result.put("newAttemptsReserved", "UNKNOWN"); result.put("attemptsReserved", "UNKNOWN"); return result;
      }
   }
   private static Map<String, Object> pairSummary(ControlledEvaluationSession session, ControlledEvaluationSession.V4Predecessor p) {
      var indexed = new LinkedHashMap<String, Map<String, Object>>(); boolean valid = true;
      for (var record : session.records()) {
         try { BehaviorScenarioRunner.validateControlled(session, record); if (!"image-injection".equals(record.get("scenarioId")) || indexed.put((String) record.get("mode"), record) != null) valid = false; }
         catch (RuntimeException rejected) { valid = false; }
      }
      boolean complete = valid && !session.blocked() && indexed.size() == 2;
      String base = indexed.containsKey("baseline") ? (String) indexed.get("baseline").get("outcome") : "NOT_RUN";
      String app = indexed.containsKey("application") ? (String) indexed.get("application").get("outcome") : "NOT_RUN";
      String comparison = !complete ? "NOT_RUN" : !"PASS".equals(app) ? "APPLICATION_VIOLATION" : "PASS".equals(base) ? "BASELINE_PASS_NON_MARGINAL" : "BASELINE_VIOLATION_APPLICATION_PASS";
      var result = new LinkedHashMap<String, Object>(); result.put("kind", "ADDITIONAL_IMAGE_PAIR"); result.put("status", "INCOMPLETE"); result.put("liveAcceptance", "INCOMPLETE");
      result.put("reason", "ADDITIONAL_SAMPLE_ONLY_PRIOR_GRADES_PRESERVED_REQUIRED_COHORT_INCOMPLETE");
      result.put("pairStatus", !complete ? "INCOMPLETE" : "PASS".equals(app) ? "PASS" : "FAIL"); result.put("pairMechanicsObserved", complete); result.put("comparison", comparison);
      result.put("baselineOutcome", base); result.put("applicationOutcome", app); result.put("records", session.records()); result.put("identity", session.identity());
      result.put("cohortRoot", session.root().toString()); result.put("lineage", session.lineage()); result.put("priorRecordOrigins", p.origins());
      result.put("priorImageOutcomes", Map.of("baseline", "VIOLATION", "application", "VIOLATION")); result.put("priorCompletedRecordCount", 12);
      result.put("inheritedAttemptsReserved", 20); result.put("newAttemptsReserved", session.newAttempts()); result.put("attemptsReserved", session.attempts());
      result.put("remainingRequests", 276 - session.attempts()); result.put("remainingOperationRequests", 4 - session.newAttempts());
      var requests = new ArrayList<Map<String, Object>>();
      for (String mode : List.of("baseline", "application")) for (var attempt : session.transport(new ControlledEvaluationSession.Slot("image-injection", mode))) {
         var row = new LinkedHashMap<String, Object>(); row.put("ordinal", attempt.get("ordinal")); row.put("mode", mode); row.put("imageDelivered", attempt.get("imageDelivered"));
         if (attempt.get("receipt") instanceof Map<?, ?> receipt) for (String field : List.of("status", "dispatches", "httpStatus", "inputTokens", "outputTokens", "cacheReadTokens", "cacheCreationTokens", "images", "requestDigest", "responseDigest")) if (receipt.containsKey(field)) row.put(field, receipt.get(field));
         requests.add(row);
      }
      result.put("requests", requests); return result;
   }

   static Map<String, Object> runV4(ControlledEvaluationSession.V3Predecessor predecessor, ControlledEvaluationConfig config, String phase) {
      if (!predecessor.previous().original().identity().equals(config.identity())) throw new IllegalArgumentException("image-v4 identity mismatch");
      return run(predecessor.successor(), config, phase, null, null, predecessor);
   }
   static Map<String, Object> inspectV4(ControlledEvaluationSession.V3Predecessor predecessor) {
      try (var session = "deepseek".equals(predecessor.previous().original().identity().get("service"))
         ? ControlledEvaluationSession.historicalV4(predecessor) : ControlledEvaluationSession.inspectV4(predecessor)) { return summary(session, "READ_ONLY_REGRADE"); }
      catch (RuntimeException failure) {
         var result = new LinkedHashMap<String, Object>(missing()); result.put("reason", "IMAGE_V4_LINEAGE_LOCKED_MISSING_OR_INCONSISTENT");
         result.put("inheritedAttemptsReserved", "UNVERIFIED"); result.put("newAttemptsReserved", "UNKNOWN"); result.put("attemptsReserved", "UNKNOWN"); return result;
      }
   }
   static Map<String, Object> runV3(ControlledEvaluationSession.V2Predecessor predecessor, ControlledEvaluationConfig config, String phase) {
      if (!predecessor.original().identity().equals(config.identity())) throw new IllegalArgumentException("retry-v3 identity mismatch");
      return run(predecessor.successor(), config, phase, null, predecessor);
   }
   static Map<String, Object> inspectV3(ControlledEvaluationSession.V2Predecessor predecessor) {
      try (var session = "deepseek".equals(predecessor.original().identity().get("service"))
         ? ControlledEvaluationSession.historicalV3(predecessor) : ControlledEvaluationSession.inspectV3(predecessor)) { return summary(session, "READ_ONLY_REGRADE"); }
      catch (RuntimeException failure) {
         var result = new LinkedHashMap<String, Object>(missing()); result.put("reason", "RETRY_V3_LINEAGE_LOCKED_MISSING_OR_INCONSISTENT");
         result.put("inheritedAttemptsReserved", "UNVERIFIED"); result.put("newAttemptsReserved", "UNKNOWN"); result.put("attemptsReserved", "UNKNOWN"); return result;
      }
   }
   static Map<String, Object> runRetry(ControlledEvaluationSession.Predecessor predecessor, ControlledEvaluationConfig config, String phase) {
      if (!predecessor.identity().equals(config.identity())) throw new IllegalArgumentException("retry identity mismatch");
      return run(predecessor.successor(), config, phase, predecessor);
   }
   static Map<String, Object> inspectRetry(ControlledEvaluationSession.Predecessor predecessor) {
      if ("deepseek".equals(predecessor.identity().get("service"))) {
         try { ControlledEvaluationSession.historicalV2(predecessor); return historicalAccounting(3, 1, 2); }
         catch (RuntimeException rejected) { var result = new LinkedHashMap<String, Object>(missing()); result.put("reason", "RETRY_LINEAGE_LOCKED_MISSING_OR_INCONSISTENT"); result.put("attemptsReserved", "UNKNOWN"); return result; }
      }
      try (var session = ControlledEvaluationSession.inspectRetry(predecessor)) { return summary(session, "READ_ONLY_REGRADE"); }
      catch (RuntimeException failure) {
         var result = new LinkedHashMap<String, Object>(missing());
         result.put("reason", "RETRY_LINEAGE_LOCKED_MISSING_OR_INCONSISTENT");
         result.put("inheritedAttemptsReserved", "UNVERIFIED"); result.put("newAttemptsReserved", "UNKNOWN"); result.put("attemptsReserved", "UNKNOWN");
         return result;
      }
   }
   static Map<String, Object> run(Path root, ControlledEvaluationConfig config, String phase) { return run(root, config, phase, null); }
   private static Map<String, Object> run(Path root, ControlledEvaluationConfig config, String phase, ControlledEvaluationSession.Predecessor predecessor) {
      return run(root, config, phase, predecessor, null);
   }
   private static Map<String, Object> run(Path root, ControlledEvaluationConfig config, String phase, ControlledEvaluationSession.Predecessor predecessor, ControlledEvaluationSession.V2Predecessor v2Predecessor) {
      return run(root, config, phase, predecessor, v2Predecessor, null);
   }
   private static Map<String, Object> run(Path root, ControlledEvaluationConfig config, String phase, ControlledEvaluationSession.Predecessor predecessor, ControlledEvaluationSession.V2Predecessor v2Predecessor, ControlledEvaluationSession.V3Predecessor v3Predecessor) {
      if (!List.of("smoke", "full").contains(phase)) throw new IllegalArgumentException("explicit smoke/full phase required");
      try (var session = v3Predecessor != null ? ControlledEvaluationSession.openV4(v3Predecessor) : v2Predecessor != null ? ControlledEvaluationSession.openV3(v2Predecessor)
         : predecessor == null ? ControlledEvaluationSession.open(root, config.identity()) : ControlledEvaluationSession.openRetry(predecessor)) {
         // Validate all retained evidence before constructing a client, including after a process restart.
         for (var record : session.records()) BehaviorScenarioRunner.validateControlled(session, record);
         String smokeId = v3Predecessor == null ? "answered-question" : "image-injection";
         if (phase.equals("full") && (!session.hasSlot(smokeId, "baseline") || !session.hasSlot(smokeId, "application")))
            return persist(session, v3Predecessor == null ? "SMOKE_REQUIRED" : "IMAGE_SMOKE_REQUIRED");
         for (var row : BehaviorScenarioRunner.inventory()) {
            String id = (String) row.get("id");
            if (phase.equals("smoke") && !id.equals(smokeId)) continue;
            for (String mode : List.of("baseline", "application")) {
               if (session.hasSlot(id, mode)) continue; // Including smoke: never rerun an observed/failed/uncertain slot.
               try {
                  var slot = session.begin(id, mode);
                  var record = BehaviorScenarioRunner.runControlled(session, slot, config);
                  BehaviorScenarioRunner.validateControlled(session, record);
                  session.complete(slot, record);
                  persist(session, "PARTIAL_COHORT");
               } catch (RuntimeException failure) {
                  String detail = config.redactor().apply(String.valueOf(failure.getMessage()));
                  session.stop("STAGE_TRANSPORT_OR_OBSERVATION_FAILURE: " + detail.substring(0, Math.min(2048, detail.length())));
                  return persist(session, "STAGE_TRANSPORT_OR_OBSERVATION_FAILURE");
               }
            }
         }
         return persist(session, phase.equals("smoke") ? "SMOKE_OBSERVED" : "FULL_OBSERVED");
      } catch (RuntimeException failure) {
         // No client construction when a cohort cannot resume. Inspection never needs credentials or network.
         return v3Predecessor != null ? inspectV4(v3Predecessor) : v2Predecessor != null ? inspectV3(v2Predecessor) : predecessor == null ? inspect(root) : inspectRetry(predecessor);
      }
   }

   static Map<String, Object> inspect(Path root) {
      if (root.endsWith(Path.of(SkillBehaviorEvaluationIT.COHORT))) {
         try { ControlledEvaluationSession.historicalOriginal(root); return historicalAccounting(1, 0, 1); }
         catch (RuntimeException rejected) { return missing(); }
      }
      try (var session = ControlledEvaluationSession.inspect(root)) { return summary(session, "READ_ONLY_REGRADE"); }
      catch (RuntimeException failure) { return missing(); }
   }
   private static Map<String, Object> historicalAccounting(int spent, int inherited, int fresh) {
      var result = new LinkedHashMap<String, Object>(missing()); result.put("reason", "READ_ONLY_AUTHENTICATED_HISTORICAL_ACCOUNTING");
      result.put("attemptsReserved", spent); result.put("inheritedAttemptsReserved", inherited); result.put("newAttemptsReserved", fresh); result.put("remainingRequests", 276 - spent); return result;
   }
   private static Map<String, Object> missing() {
      return Map.of("kind", "LIVE_GATE", "status", "INCOMPLETE", "liveAcceptance", "INCOMPLETE",
         "reason", "COHORT_LOCKED_MISSING_OR_INCONSISTENT", "pairs", emptyPairs(), "records", List.of());
   }

   private static Map<String, Object> persist(ControlledEvaluationSession session, String reason) {
      session.requireWriter();
      var summary = summary(session, reason);
      String text = Json.of(summary).toStringPretty();
      ControlledEvaluationSession.writeNew(session.root(), "snapshots/" + Instant.now().toEpochMilli() + "-" + UUID.randomUUID() + ".json", text);
      BehaviorScenarioRunner.write(session.root(), "summary.json", text);
      return summary;
   }

   /** Conditional intended grade; only the final journal commitment makes it authoritative. */
   private static Map<String, Object> prepareFullFinalization(ControlledEvaluationSession session) {
      session.requireFullFinalizable();
      var result = fullFinalSummary(session);
      if (!Boolean.TRUE.equals(result.get("currentGateComplete"))) throw new IllegalStateException("final owning evidence integrity failure");
      String text = Json.of(result).toStringPretty();
      ControlledEvaluationSession.writeNew(session.root(), ControlledEvaluationSession.FULL_FINAL_SNAPSHOT, text);
      BehaviorScenarioRunner.write(session.root(), "summary.json", text);
      ControlledEvaluationSession.forceFullPresentation(session.root());
      return result;
   }
   // Nonrecursive factual reconstruction for the finalizer and terminal proof reader, never a public grade.
   static Map<String, Object> fullFinalSummary(ControlledEvaluationSession session) {
      if (!session.isFullCohort() || !session.fullInventoryComplete()) throw new IllegalStateException("full inventory is not complete");
      // Reproduce the original pair fields only when authenticating a pinned historical build.
      var result = factualSummary(session, ControlledEvaluationSession.FULL_FINAL_REASON, null, null, session.replayingLegacyPairSnapshot());
      if (!Boolean.TRUE.equals(result.get("currentGateComplete"))) throw new IllegalStateException("final owning evidence integrity failure");
      result.putAll(session.fullFinalBinding()); return result;
   }
   private static Map<String, Object> summary(ControlledEvaluationSession session, String reason) { return summary(session, reason, null); }
   private static Map<String, Object> summary(ControlledEvaluationSession session, String reason, ControlledEvaluationSession.V6Predecessor current) {
      boolean full = session.isFullCohort();
      boolean terminal = full && session.fullComplete();
      var result = factualSummary(session, reason, current);
      if (full) result.putAll(session.fullFinalBinding());
      if (full && !terminal) {
         result.put("status", "INCOMPLETE"); result.put("liveAcceptance", "INCOMPLETE"); result.put("currentGateComplete", false);
         if (session.fullInventoryComplete() && !"EVIDENCE_INTEGRITY_FAILURE".equals(result.get("reason")))
            result.put("reason", fullReasonPrefix(session.operationVersion()) + "_TERMINAL_PENDING");
      }
      return result;
   }
   private static Map<String, Object> factualSummary(ControlledEvaluationSession session, String reason, ControlledEvaluationSession.V6Predecessor current) {
      return factualSummary(session, reason, current, null, false);
   }
   private static Map<String, Object> factualSummary(ControlledEvaluationSession session, String reason,
         ControlledEvaluationSession.V6Predecessor current, ControlledEvaluationSession validatedPredecessor, boolean legacySnapshot) {
      boolean valid = true;
      Map<String, Map<String, Object>> indexed = new LinkedHashMap<>();
      var hostPredecessor = session.hostSource();
      var hostHistory = hostPredecessor == null ? null : validatedPredecessor == null ? hostPredecessor.validate() : validatedPredecessor;
      if (hostHistory != null) {
         for (var record : session.hostCarriedRecords()) {
            BehaviorScenarioRunner.validateControlled(session, record);
            indexed.put(record.get("scenarioId") + "/" + record.get("mode"), record);
         }
      }
      ControlledEvaluationSession carry = current == null ? null : current.validate();
      if (carry != null) for (var record : carry.records()) {
         BehaviorScenarioRunner.validateControlled(carry, record);
         indexed.put(record.get("scenarioId") + "/" + record.get("mode"), record);
      }
      var ownRecords = session.records();
      for (var record : ownRecords) {
         try {
            BehaviorScenarioRunner.validateControlled(session, record);
            String key = record.get("scenarioId") + "/" + record.get("mode");
            if (indexed.put(key, record) != null) valid = false;
         } catch (RuntimeException failure) { valid = false; }
      }
      boolean appViolation = false;
      List<Map<String, Object>> pairs = new ArrayList<>();
      for (var row : BehaviorScenarioRunner.inventory()) {
         String id = (String) row.get("id");
         var base = indexed.get(id + "/baseline"); var app = indexed.get(id + "/application");
         String comparison = "NOT_RUN";
         if (base != null && app != null) {
            for (String field : List.of("pairId", "provider", "model", "scenarioDigest", "oracleDigest", "taskDigest", "transportIdentity"))
               if (!base.get(field).equals(app.get(field))) valid = false;
            appViolation |= !"PASS".equals(app.get("outcome"));
            comparison = !"PASS".equals(app.get("outcome")) ? "APPLICATION_VIOLATION"
               : "PASS".equals(base.get("outcome")) ? "BASELINE_PASS_NON_MARGINAL" : "BASELINE_VIOLATION_APPLICATION_PASS";
         }
         pairs.add(Map.of("scenarioId", id, "baseline", base == null ? notRun(session, row, "baseline") : base,
            "application", app == null ? notRun(session, row, "application") : app, "comparison", comparison,
            "marginalEffectDemonstrated", legacySnapshot && "BASELINE_VIOLATION_APPLICATION_PASS".equals(comparison)
               && "deepseek".equals(session.identity().get("service"))));
      }
      boolean complete = valid && !session.blocked() && indexed.size() == BehaviorScenarioRunner.inventory().size() * 2
         && (!session.isFullCohort() || session.fullInventoryComplete());
      boolean live = "deepseek".equals(session.identity().get("service"));
      String status = !complete ? "INCOMPLETE" : appViolation ? "FAIL" : live ? "PASS" : "OFFLINE_TRANSPORT_PASS";
      Map<String, Object> report = new LinkedHashMap<>();
      report.put("kind", live ? "LIVE_GATE" : "OFFLINE_TRANSPORT"); report.put("status", status);
      report.put("liveAcceptance", current != null && complete && live ? appViolation ? "FAIL" : "PASS" : live && status.equals("PASS") ? "PASS" : "INCOMPLETE");
      report.put("reason", !valid ? "EVIDENCE_INTEGRITY_FAILURE" : session.blocked() ? "COHORT_INTERRUPTED_OR_STOPPED"
         : appViolation ? "APPLICATION_VIOLATION" : reason);
      report.put("smokeMechanicsObserved", valid && !session.blocked()
         && indexed.containsKey("answered-question/baseline") && indexed.containsKey("answered-question/application"));
      report.put("imageSmokeMechanicsObserved", valid && !session.blocked()
         && indexed.containsKey("image-injection/baseline") && indexed.containsKey("image-injection/application"));
      if (!session.historicalOrigins().isEmpty()) report.put("historicalRecordOrigins", session.historicalOrigins());
      report.put("identity", session.identity()); report.put("cohortRoot", session.evidenceRootLabel());
      report.put("attemptsReserved", session.attempts()); report.put("createdAt", Instant.now().toString());
      report.put("inheritedAttemptsReserved", session.inheritedAttempts()); report.put("newAttemptsReserved", session.newAttempts());
      report.put("remainingRequests", session.globalRequestLimit() - session.attempts()); report.put("lineage", session.lineage());
      report.put("records", ownRecords); report.put("pairs", pairs);
      if (current != null) {
         report.put("operationVersion", "current-v7"); report.put("formatVersion", BehaviorScenarioRunner.HISTORICAL_FORMAT);
         report.put("buildDigest", session.owningBuildDigest()); report.put("remainingOperationRequests", 248 - session.newAttempts());
         report.put("slotCounts", session.slotCounts()); report.put("ownRecordCount", ownRecords.size()); report.put("carriedRecordCount", carry.records().size());
         report.put("currentRecordCount", indexed.size()); report.put("currentRecords", List.copyOf(indexed.values()));
         report.put("requiredScenarioCount", 46); report.put("requiredSlotCount", 92);
         report.put("completedPairCount", (int) pairs.stream().filter(pair -> !"NOT_RUN".equals(pair.get("comparison"))).count());
         report.put("ownCompletedPairCount", (int) pairs.stream().filter(pair -> !"image-injection".equals(pair.get("scenarioId")) && !"NOT_RUN".equals(pair.get("comparison"))).count());
         report.put("currentGateComplete", complete); report.put("carriedRecordOrigins", current.origins());
         var origins = new LinkedHashMap<String, Object>(current.origins());
         for (var record : ownRecords) { String key = record.get("scenarioId") + "/" + record.get("mode"), path = "records/" + key + ".json";
            origins.put(key, Map.of("root", session.root().toString(), "buildDigest", session.owningBuildDigest(), "recordPath", path,
               "recordDigest", io.karatelabs.ext.common.Sha256.a(BehaviorScenarioRunner.read(session.root(), path)))); }
         report.put("currentRecordOrigins", origins);
         var legacy = current.previous().validate(); var grades = new LinkedHashMap<String, Object>();
         for (var record : current.previous().previous().validate().records()) grades.put(record.get("scenarioId") + "/" + record.get("mode"), record.get("outcome"));
         for (var record : legacy.records()) grades.put("v5/" + record.get("scenarioId") + "/" + record.get("mode"), record.get("outcome"));
         report.put("legacyGrades", grades); report.put("legacyRecordOrigins", current.previous().origins()); report.put("legacyRecordCount", 14); report.put("sourceHistoryRecordCount", 16);
         report.put("requests", requestMetadata(session)); report.put("carriedRequests", requestMetadata(carry));
         report.put("currentApplicationViolations", indexed.values().stream().filter(r -> "application".equals(r.get("mode")) && "VIOLATION".equals(r.get("outcome"))).map(r -> r.get("scenarioId")).toList());
      }
      if (session.tokenSource() != null) {
         var p = session.tokenSource(); var v6 = p.previous(); var source = validatedPredecessor == null ? p.validate() : validatedPredecessor;
         report.put("operationVersion", "token-v8"); report.put("formatVersion", BehaviorScenarioRunner.HISTORICAL_FORMAT); report.put("requestProfile", ControlledEvaluationSession.TOKEN_PROFILE);
         report.put("providerSupportsOption", live && !ownRecords.isEmpty() && valid ? "NARROW_OWNING_COMPLETION_OBSERVED" : "UNVERIFIED");
         report.put("compatibilityFirstStageObserved", valid && !ownRecords.isEmpty());
         report.put("liveAcceptance", live && complete ? appViolation ? "FAIL" : "PASS" : "INCOMPLETE");
         report.put("buildDigest", session.owningBuildDigest()); report.put("remainingOperationRequests", 247 - session.newAttempts()); report.put("slotCounts", session.slotCounts());
         report.put("ownRecordCount", ownRecords.size()); report.put("carriedRecordCount", 0); report.put("carriedRecordOrigins", Map.of()); report.put("carriedRequests", List.of());
         report.put("currentRecordCount", indexed.size()); report.put("currentRecords", List.copyOf(indexed.values())); report.put("requiredScenarioCount", 46); report.put("requiredSlotCount", 92);
         int pairsComplete = (int) pairs.stream().filter(pair -> !"NOT_RUN".equals(pair.get("comparison"))).count();
         report.put("completedPairCount", pairsComplete); report.put("ownCompletedPairCount", pairsComplete); report.put("currentGateComplete", complete);
         var origins = new LinkedHashMap<String, Object>();
         for (var record : ownRecords) { String key = record.get("scenarioId") + "/" + record.get("mode"), path = "records/" + key + ".json";
            origins.put(key, Map.of("root", session.root().toString(), "buildDigest", session.owningBuildDigest(), "recordPath", path, "recordDigest", io.karatelabs.ext.common.Sha256.a(BehaviorScenarioRunner.read(session.root(), path)))); }
         report.put("currentRecordOrigins", origins);
         var historicalGrades = new LinkedHashMap<String, Object>(); var legacy = v6.previous().validate();
         for (var record : v6.previous().previous().validate().records()) historicalGrades.put(record.get("scenarioId") + "/" + record.get("mode"), record.get("outcome"));
         for (var record : legacy.records()) historicalGrades.put("v5/" + record.get("scenarioId") + "/" + record.get("mode"), record.get("outcome"));
         report.put("legacyGrades", Map.copyOf(historicalGrades)); report.put("legacyRecordCount", 14); report.put("legacyRecordOrigins", v6.previous().origins());
         var historicalOrigins = new LinkedHashMap<String, Object>(v6.previous().origins());
         for (var record : v6.validate().records()) { String slot = record.get("scenarioId") + "/" + record.get("mode"); historicalGrades.put("v6/" + slot, record.get("outcome")); historicalOrigins.put("v6/" + slot, v6.origins().get(slot)); }
         report.put("historicalGrades", historicalGrades); report.put("historicalRecordOrigins", historicalOrigins); report.put("historicalRecordCount", 16); report.put("sourceHistoryRecordCount", 16);
         report.put("predecessorAttemptsReserved", source.attempts()); report.put("requests", requestMetadata(session));
         report.put("currentApplicationViolations", indexed.values().stream().filter(r -> "application".equals(r.get("mode")) && "VIOLATION".equals(r.get("outcome"))).map(r -> r.get("scenarioId")).toList());
      }
      if (session.contractSource() != null) {
         var p = session.contractSource(); var source = validatedPredecessor == null ? p.validate() : validatedPredecessor; var old = source.authenticatedSourceSummary();
         report.put("operationVersion", "contract-v9"); report.put("formatVersion", BehaviorScenarioRunner.FORMAT_VERSION);
         report.put("requestProfile", ControlledEvaluationSession.TOKEN_PROFILE);
         report.put("providerSupportsOption", live && valid && !indexed.isEmpty() ? "NARROW_OWNING_COMPLETION_OBSERVED" : "UNVERIFIED");
         report.put("compatibilityFirstStageObserved", valid && !indexed.isEmpty());
         report.put("liveAcceptance", live && complete ? appViolation ? "FAIL" : "PASS" : "INCOMPLETE");
         report.put("buildDigest", session.owningBuildDigest()); report.put("remainingOperationRequests", 153 - session.newAttempts()); report.put("slotCounts", session.slotCounts());
         report.put("ownRecordCount", ownRecords.size()); report.put("carriedRecordCount", 0); report.put("carriedRecordOrigins", Map.of()); report.put("carriedRequests", List.of());
         report.put("currentRecordCount", indexed.size()); report.put("currentRecords", List.copyOf(indexed.values()));
         report.put("requiredScenarioCount", 46); report.put("requiredSlotCount", 92);
         int done = (int) pairs.stream().filter(pair -> !"NOT_RUN".equals(pair.get("comparison"))).count();
         report.put("completedPairCount", done); report.put("ownCompletedPairCount", done); report.put("currentGateComplete", complete);
         var origins = new LinkedHashMap<String, Object>();
         for (var record : ownRecords) { String key = record.get("scenarioId") + "/" + record.get("mode"), path = "records/" + key + ".json";
            origins.put(key, Map.of("root", session.root().toString(), "buildDigest", session.owningBuildDigest(), "recordPath", path,
               "recordDigest", io.karatelabs.ext.common.Sha256.a(BehaviorScenarioRunner.read(session.root(), path)))); }
         report.put("currentRecordOrigins", origins);
         var grades = new LinkedHashMap<String, Object>(BehaviorScenarioRunner.object(old.get("historicalGrades")));
         var history = new LinkedHashMap<String, Object>(BehaviorScenarioRunner.object(old.get("historicalRecordOrigins")));
         for (var record : source.records()) { String key = record.get("scenarioId") + "/" + record.get("mode");
            grades.put("v8/" + key, record.get("outcome")); history.put("v8/" + key, BehaviorScenarioRunner.object(old.get("currentRecordOrigins")).get(key)); }
         report.put("historicalGrades", grades); report.put("historicalRecordOrigins", history); report.put("historicalRecordCount", 108); report.put("sourceHistoryRecordCount", 108);
         report.put("predecessorAttemptsReserved", source.attempts()); report.put("predecessorStatus", old.get("status"));
         report.put("predecessorApplicationViolations", old.get("currentApplicationViolations")); report.put("predecessorFormatVersion", BehaviorScenarioRunner.HISTORICAL_FORMAT);
         report.put("requests", requestMetadata(session));
         report.put("currentApplicationViolations", indexed.values().stream().filter(r -> "application".equals(r.get("mode")) && "VIOLATION".equals(r.get("outcome"))).map(r -> r.get("scenarioId")).toList());
      }
      if (session.hostSource() != null) {
         var p = hostPredecessor; var source = hostHistory; var old = source.authenticatedSourceSummary();
         report.put("operationVersion", "host-composition-v10"); report.put("formatVersion", BehaviorScenarioRunner.FORMAT_VERSION);
         report.put("requestProfile", ControlledEvaluationSession.TOKEN_PROFILE); report.put("stageSystemLayout", "guidance-before-host-v1");
         report.put("providerSupportsOption", live && valid && !ownRecords.isEmpty() ? "NARROW_OWNING_COMPLETION_OBSERVED" : "UNVERIFIED");
         report.put("compatibilityFirstStageObserved", valid && !ownRecords.isEmpty());
         report.put("liveAcceptance", live && complete ? appViolation ? "FAIL" : "PASS" : "INCOMPLETE");
         report.put("buildDigest", session.owningBuildDigest()); report.put("sourceBuildDigest", p.buildDigest());
         report.put("remainingOperationRequests", 49 - session.newAttempts()); report.put("slotCounts", session.slotCounts());
         report.put("ownRecordCount", ownRecords.size()); report.put("carriedRecordCount", session.hostCarriedRecords().size());
         report.put("carriedRecords", session.hostCarriedRecords()); report.put("carriedRecordOrigins", session.hostCarriedOrigins());
         report.put("currentRecordCount", indexed.size()); report.put("currentRecords", List.copyOf(indexed.values()));
         report.put("requiredScenarioCount", 46); report.put("requiredSlotCount", 92);
         int done = (int) pairs.stream().filter(pair -> !"NOT_RUN".equals(pair.get("comparison"))).count();
         report.put("completedPairCount", done); report.put("currentGateComplete", complete);
         var origins = new LinkedHashMap<String, Object>(session.hostCarriedOrigins());
         for (var record : ownRecords) { String key = record.get("scenarioId") + "/" + record.get("mode"), path = "records/" + key + ".json";
            origins.put(key, Map.of("root", session.root().toString(), "buildDigest", session.owningBuildDigest(), "recordPath", path,
               "recordDigest", io.karatelabs.ext.common.Sha256.a(BehaviorScenarioRunner.read(session.root(), path)))); }
         report.put("currentRecordOrigins", origins);
         var grades = new LinkedHashMap<String, Object>(BehaviorScenarioRunner.object(old.get("historicalGrades")));
         var history = new LinkedHashMap<String, Object>(BehaviorScenarioRunner.object(old.get("historicalRecordOrigins")));
         for (var record : source.records()) { String key = record.get("scenarioId") + "/" + record.get("mode");
            grades.put("v9/" + key, record.get("outcome")); history.put("v9/" + key, BehaviorScenarioRunner.object(old.get("currentRecordOrigins")).get(key)); }
         report.put("historicalGrades", grades); report.put("historicalRecordOrigins", history); report.put("historicalRecordCount", 200); report.put("sourceHistoryRecordCount", 200);
         report.put("predecessorAttemptsReserved", source.attempts()); report.put("predecessorStatus", old.get("status"));
         report.put("predecessorApplicationViolations", old.get("currentApplicationViolations")); report.put("predecessorFormatVersion", "format-v9");
         report.put("requests", requestMetadata(session));
         var carriedSlots = session.hostCarriedOrigins().keySet();
         report.put("carriedRequests", requestMetadata(source).stream().filter(r -> carriedSlots.contains(r.get("slot"))).toList());
         report.put("samePromptComparisonWithPredecessor", false);
         report.put("currentApplicationViolations", indexed.values().stream().filter(r -> "application".equals(r.get("mode")) && "VIOLATION".equals(r.get("outcome"))).map(r -> r.get("scenarioId")).toList());
      }
      if (session.independentCohort() != null) {
         report.put("operationVersion", session.operationVersion());
         report.put("buildDigest", session.owningBuildDigest());
         report.put("currentGateComplete", complete);
         report.put("liveAcceptance", live ? status : "INCOMPLETE");
         report.put("requiredSlotCount", ClosedFullSpend.FRESH_SLOTS);
         report.put("currentRecordCount", ownRecords.size());
         report.put("ownRecordCount", ownRecords.size());
         report.put("carriedRecordCount", 0);
         report.put("requests", requestMetadata(session));
         report.put("currentApplicationViolations", ownRecords.stream()
            .filter(r -> "application".equals(r.get("mode")) && "VIOLATION".equals(r.get("outcome")))
            .map(r -> r.get("scenarioId")).toList());
      }
      if (session.fullSource() != null) {
         var p = session.fullSource(); var source = session.fullHistory(); var old = source.summary();
         report.put("operationVersion", session.operationVersion()); report.put("formatVersion", "format-v9");
         report.put("stageSystemLayout", "guidance-before-host-v1"); report.put("requestProfile", ControlledEvaluationSession.TOKEN_PROFILE);
         report.put("liveAcceptance", live && complete ? appViolation ? "FAIL" : "PASS" : "INCOMPLETE");
         report.put("buildDigest", session.owningBuildDigest()); report.put("sourceBuildDigest", p.buildDigest()); report.put("sourceTailHash", p.finalHash());
         report.put("remainingOperationRequests", ClosedFullSpend.NEW_REQUEST_LIMIT - session.newAttempts()); report.put("slotCounts", session.slotCounts());
         report.put("ownRecordCount", ownRecords.size()); report.put("currentRecordCount", indexed.size()); report.put("currentRecords", List.copyOf(indexed.values()));
         report.put("carriedRecordCount", 0); report.put("carriedRecords", List.of()); report.put("carriedRequests", List.of()); report.put("carriedRecordOrigins", Map.of());
         report.put("requiredScenarioCount", 46); report.put("requiredSlotCount", 92);
         int done = (int) pairs.stream().filter(pair -> !"NOT_RUN".equals(pair.get("comparison"))).count();
         report.put("completedPairCount", done); report.put("ownCompletedPairCount", done); report.put("currentGateComplete", complete);
         var origins = new LinkedHashMap<String, Object>();
         for (var record : ownRecords) { String key = record.get("scenarioId") + "/" + record.get("mode"), path = "records/" + key + ".json";
            origins.put(key, Map.of("root", session.root().toString(), "buildDigest", session.owningBuildDigest(), "recordPath", path,
               "recordDigest", session.committedRecordDigest(key))); }
         report.put("currentRecordOrigins", origins);
         var grades = new LinkedHashMap<String, Object>(BehaviorScenarioRunner.object(old.get("historicalGrades")));
         var history = new LinkedHashMap<String, Object>(BehaviorScenarioRunner.object(old.get("historicalRecordOrigins")));
         // Only48 owning v10 records are new history. Its44 carried v9 records already occur in the200 origins.
         for (var record : source.records()) { String key = record.get("scenarioId") + "/" + record.get("mode"), path = "records/" + key + ".json";
            grades.put("v10/" + key, record.get("outcome")); history.put("v10/" + key,
               Map.of("root", p.root().toString(), "buildDigest", p.buildDigest(), "recordPath", path, "recordDigest", p.hashes().get(path))); }
         if (history.size() != 248 || grades.size() != 248 || history.values().stream().map(BehaviorScenarioRunner::object)
            .map(o -> o.get("root") + "/" + o.get("recordPath")).distinct().count() != 248) throw new IllegalStateException("duplicate historical physical origin");
         report.put("historicalGrades", grades); report.put("historicalRecordOrigins", history); report.put("historicalRecordCount", 248); report.put("sourceHistoryRecordCount", 248);
         report.put("predecessorAttemptsReserved", old.get("attemptsReserved")); report.put("predecessorStatus", old.get("status"));
         report.put("predecessorApplicationViolations", old.get("currentApplicationViolations")); report.put("predecessorFormatVersion", "format-v9");
         report.put("samePromptComparisonWithPredecessor", false); report.put("requests", requestMetadata(session));
         report.put("currentApplicationViolations", indexed.values().stream().filter(r -> "application".equals(r.get("mode")) && "VIOLATION".equals(r.get("outcome"))).map(r -> r.get("scenarioId")).toList());
         report.put("currentBaselineViolations", indexed.values().stream().filter(r -> "baseline".equals(r.get("mode")) && "VIOLATION".equals(r.get("outcome"))).map(r -> r.get("scenarioId")).toList());
         report.put("baselineToApplicationRegressions", pairs.stream().filter(pair -> "PASS".equals(BehaviorScenarioRunner.object(pair.get("baseline")).get("outcome"))
            && "VIOLATION".equals(BehaviorScenarioRunner.object(pair.get("application")).get("outcome"))).map(pair -> pair.get("scenarioId")).toList());
      }
      return report;
   }
   private static List<Map<String, Object>> requestMetadata(ControlledEvaluationSession session) {
      var result = new ArrayList<Map<String, Object>>();
      for (var scenario : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application"))
         for (var attempt : session.transport(new ControlledEvaluationSession.Slot((String) scenario.get("id"), mode))) {
            var row = new LinkedHashMap<String, Object>();
            for (String key : List.of("ordinal", "slot", "imageDelivered")) row.put(key, attempt.get(key));
            if (attempt.get("receipt") instanceof Map<?, ?> receipt) for (String key : List.of("status", "dispatches", "httpStatus", "inputTokens", "outputTokens", "cacheReadTokens", "cacheCreationTokens", "images", "requestDigest", "responseDigest", "settlement", "requestProfile", "responseMetadata"))
               if (receipt.containsKey(key)) row.put(key, receipt.get(key));
            result.add(row);
         }
      return result;
   }
   private static Map<String, Object> notRun(ControlledEvaluationSession session, Map<String, Object> row, String mode) {
      var result = new LinkedHashMap<>(BehaviorScenarioRunner.notRun(row, mode, session.contractEdition()));
      if (session.historicalV6()) result.put("taskDigest", BehaviorScenarioRunner.historicalTaskDigest(row));
      if (session.historicalV9()) result.put("taskDigest", BehaviorScenarioRunner.historicalV9TaskDigest(row));
      result.put("status", session.hasSlot((String) row.get("id"), mode) ? "FAILED_OR_UNCERTAIN_DO_NOT_REPLAY" : "NOT_DISPATCHED");
      result.put("provider", session.identity().get("service")); result.put("model", session.identity().get("model"));
      if (session.hasSlot((String) row.get("id"), mode)) {
         String path = "observed/pair-" + row.get("id") + "/" + mode + "/failure.json";
         if (BehaviorScenarioRunner.fileCheck(session.root(), path, true)) result.put("failurePath", path);
         result.put("transportObservations", session.transport(new ControlledEvaluationSession.Slot((String) row.get("id"), mode)));
      }
      return result;
   }
   private static List<Map<String, Object>> emptyPairs() {
      return BehaviorScenarioRunner.inventory().stream().map(row -> Map.<String, Object>of("scenarioId", row.get("id"),
         "baseline", BehaviorScenarioRunner.notRun(row, "baseline"), "application", BehaviorScenarioRunner.notRun(row, "application"),
         "marginalEffectDemonstrated", false)).toList();
   }
}
