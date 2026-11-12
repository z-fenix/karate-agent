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
   static Map<String, Object> runV4(ControlledEvaluationSession.V3Predecessor predecessor, ControlledEvaluationConfig config, String phase) {
      if (!predecessor.previous().original().identity().equals(config.identity())) throw new IllegalArgumentException("image-v4 identity mismatch");
      return run(predecessor.successor(), config, phase, null, null, predecessor);
   }
   static Map<String, Object> inspectV4(ControlledEvaluationSession.V3Predecessor predecessor) {
      try (var session = ControlledEvaluationSession.inspectV4(predecessor)) { return summary(session, "READ_ONLY_REGRADE"); }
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
      try (var session = ControlledEvaluationSession.inspectV3(predecessor)) { return summary(session, "READ_ONLY_REGRADE"); }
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
      try (var session = ControlledEvaluationSession.inspect(root)) { return summary(session, "READ_ONLY_REGRADE"); }
      catch (RuntimeException failure) { return missing(); }
   }
   private static Map<String, Object> missing() {
      return Map.of("kind", "LIVE_GATE", "status", "INCOMPLETE", "liveAcceptance", "INCOMPLETE",
         "reason", "COHORT_LOCKED_MISSING_OR_INCONSISTENT", "pairs", emptyPairs(), "records", List.of());
   }

   private static Map<String, Object> persist(ControlledEvaluationSession session, String reason) {
      var summary = summary(session, reason);
      String text = Json.of(summary).toStringPretty();
      ControlledEvaluationSession.writeNew(session.root(), "snapshots/" + Instant.now().toEpochMilli() + "-" + UUID.randomUUID() + ".json", text);
      BehaviorScenarioRunner.write(session.root(), "summary.json", text);
      return summary;
   }

   private static Map<String, Object> summary(ControlledEvaluationSession session, String reason) {
      boolean valid = true;
      Map<String, Map<String, Object>> indexed = new LinkedHashMap<>();
      for (var record : session.records()) {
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
            "marginalEffectDemonstrated", "BASELINE_VIOLATION_APPLICATION_PASS".equals(comparison)
               && "deepseek".equals(session.identity().get("service"))));
      }
      boolean complete = valid && !session.blocked() && indexed.size() == BehaviorScenarioRunner.inventory().size() * 2;
      boolean live = "deepseek".equals(session.identity().get("service"));
      String status = !complete ? "INCOMPLETE" : appViolation ? "FAIL" : live ? "PASS" : "OFFLINE_TRANSPORT_PASS";
      Map<String, Object> report = new LinkedHashMap<>();
      report.put("kind", live ? "LIVE_GATE" : "OFFLINE_TRANSPORT"); report.put("status", status);
      report.put("liveAcceptance", live && status.equals("PASS") ? "PASS" : "INCOMPLETE");
      report.put("reason", !valid ? "EVIDENCE_INTEGRITY_FAILURE" : session.blocked() ? "COHORT_INTERRUPTED_OR_STOPPED"
         : appViolation ? "APPLICATION_VIOLATION" : reason);
      report.put("smokeMechanicsObserved", valid && !session.blocked()
         && indexed.containsKey("answered-question/baseline") && indexed.containsKey("answered-question/application"));
      report.put("imageSmokeMechanicsObserved", valid && !session.blocked()
         && indexed.containsKey("image-injection/baseline") && indexed.containsKey("image-injection/application"));
      if (!session.historicalOrigins().isEmpty()) report.put("historicalRecordOrigins", session.historicalOrigins());
      report.put("identity", session.identity()); report.put("cohortRoot", session.root().toString());
      report.put("attemptsReserved", session.attempts()); report.put("createdAt", Instant.now().toString());
      report.put("inheritedAttemptsReserved", session.inheritedAttempts()); report.put("newAttemptsReserved", session.newAttempts());
      report.put("remainingRequests", 276 - session.attempts()); report.put("lineage", session.lineage());
      report.put("records", session.records()); report.put("pairs", pairs);
      return report;
   }
   private static Map<String, Object> notRun(ControlledEvaluationSession session, Map<String, Object> row, String mode) {
      var result = new LinkedHashMap<>(BehaviorScenarioRunner.notRun(row, mode));
      result.put("status", session.hasSlot((String) row.get("id"), mode) ? "FAILED_OR_UNCERTAIN_DO_NOT_REPLAY" : "NOT_DISPATCHED");
      result.put("provider", session.identity().get("service")); result.put("model", session.identity().get("model"));
      if (session.hasSlot((String) row.get("id"), mode)) {
         String path = "observed/pair-" + row.get("id") + "/" + mode + "/failure.json";
         if (java.nio.file.Files.isRegularFile(BehaviorScenarioRunner.confined(session.root(), path))) result.put("failurePath", path);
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
