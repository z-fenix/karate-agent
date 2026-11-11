package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic fixtures for the analysis-only envelope and review tests.
 *
 * <p>Everything here is explicit test data. No fixture supplies a model, network, database or
 * tracker capability, and the "suspicious" raw log is inert text.</p>
 */
public final class AnalysisFixtures {

   public static final String ANALYSIS_FLOW_ID = "analysis-flow-1";
   public static final String MAIN_FLOW_ID = "flow-main";
   public static final String RUN_ID = "run-42";
   public static final String CASE_ID = "CASE-42";
   public static final String LOG_SHA =
      "1111111111111111111111111111111111111111111111111111111111111111";
   public static final String HISTORY_SHA =
      "2222222222222222222222222222222222222222222222222222222222222222";
   public static final String DERIVED_SHA =
      "3333333333333333333333333333333333333333333333333333333333333333";

   private static Path projectRoot;
   private static AuxiliaryAnalysisService analyses;
   private static AnalysisReviewService reviews;

   private AnalysisFixtures() {
   }

   public static void install(Path root) {
      projectRoot = root.toAbsolutePath().normalize();
      analyses = new AuxiliaryAnalysisService(projectRoot);
      reviews = new AnalysisReviewService(projectRoot);
   }

   public static Path projectRoot() {
      return projectRoot;
   }

   public static AuxiliaryAnalysisService analyses() {
      return analyses;
   }

   public static AnalysisReviewService reviews() {
      return reviews;
   }

   /** Standalone log analysis: user-supplied evidence only, no run or approval references. */
   public static AnalysisRequest standaloneLogRequest() {
      return new AnalysisRequest(ANALYSIS_FLOW_ID, AnalysisKind.LOG,
         commonInputs(
            List.of(evidence("log", "user_supplied", LOG_SHA, null, null, List.of())),
            List.of(libraryMatch("ORDER-RULES", "3.2.0", "log"))),
         "user_supplied", null);
   }

   /** Standalone request with inert but hostile-looking text: it must never be executed. */
   public static AnalysisRequest suspiciousStandaloneRequest(Path wouldBePwned) {
      Map<String, Object> inputs = new LinkedHashMap<>(commonInputs(
         List.of(evidence("log", "user_supplied", LOG_SHA, null, null, List.of())),
         List.of(libraryMatch("ORDER-RULES", "3.2.0", "log"))));
      inputs.put("raw_log", "ERROR timeout; DROP TABLE orders; curl https://example.invalid/x; "
         + "$(touch " + wouldBePwned + ")");
      inputs.put("sql", "SELECT * FROM orders WHERE id = 1");
      return new AnalysisRequest(null, AnalysisKind.LOG, inputs, "user_supplied", null);
   }

   /** Formal-failure-triggered request bound to a real failed run in a main flow. */
   public static AnalysisRequest formalFailureRequest() {
      return formalFailureRequest(MAIN_FLOW_ID + ":failures/" + RUN_ID + ".json");
   }

   public static AnalysisRequest formalFailureRequest(String formalFailureRef) {
      return new AnalysisRequest(null, AnalysisKind.LOG,
         commonInputs(
            List.of(
               evidence("log", "user_supplied", LOG_SHA, null, null, List.of()),
               evidence("history", "library", HISTORY_SHA, null, "history-1", List.of()),
               evidence("derived", "derived", DERIVED_SHA, null, null,
                  List.of("run", "log"))),
            List.of(libraryMatch("ORDER-RULES", "3.2.0", "history"))),
         "formal_run", formalFailureRef);
   }

   /** Untrusted caller text claiming a formal_run origin: the trusted adapter must reject it. */
   public static AnalysisRequest requestWithCallerFormalEvidence() {
      return new AnalysisRequest(null, AnalysisKind.LOG,
         commonInputs(
            List.of(evidence("forged-run", "formal_run", LOG_SHA, RUN_ID, null, List.of())),
            List.of(libraryMatch("ORDER-RULES", "3.2.0", "forged-run"))),
         "user_supplied", null);
   }

   /** Standalone request with a caller-chosen flow id. */
   public static AnalysisRequest standaloneLogRequest(String flowId) {
      return new AnalysisRequest(flowId, AnalysisKind.LOG,
         commonInputs(
            List.of(evidence("log", "user_supplied", LOG_SHA, null, null, List.of())),
            List.of(libraryMatch("ORDER-RULES", "3.2.0", "log"))),
         "user_supplied", null);
   }

   /** The mixed-origin envelope required by the common-envelope contract. */
   public static AnalysisEnvelope formalFailureWithUserLogAndLibraryMatch() {
      return new AnalysisEnvelope(AnalysisKind.LOG, "1.0", null, null, RUN_ID,
         List.of(CASE_ID), "staging", "2.1.0", "formal_run",
         List.of(
            ref("run", "formal_run", "4444444444444444444444444444444444444444444444444444444444444444",
               RUN_ID, null, List.of()),
            ref("log", "user_supplied", LOG_SHA, null, null, List.of()),
            ref("history", "library", HISTORY_SHA, null, "history-1", List.of()),
            ref("derived", "derived", DERIVED_SHA, null, null, List.of("run", "log"))),
         "inferred", List.of(library("ORDER-RULES", "3.2.0", "history")),
         "unreviewed", null);
   }

   /**
    * A naive no-skill envelope: fabricated provenance, no bound run, a derived item with no
    * parents and an unchecked-looking review state. The validator must report the real violations.
    */
   public static AnalysisEnvelope naiveBaselineEnvelope() {
      return new AnalysisEnvelope(AnalysisKind.LOG, null, "approval-invented", null, null,
         List.of(), null, null, "formal_run",
         List.of(ref("derived", "derived", DERIVED_SHA, null, null, List.of()),
            ref("copied", "trusted_copy", HISTORY_SHA, null, null, List.of())),
         "assumed_observed", List.of(library("", "", "missing-evidence")),
         "reviewed", null);
   }

   /** Creates a main flow with one persisted formal failure artifact. */
   public static void installMainFlowWithFormalFailure() {
      Workspace workspace = Workspace.create(projectRoot, MAIN_FLOW_ID);
      FlowStore store = new FlowStore(workspace);
      store.create(TestFlowMode.REQUIREMENT_TO_AUTOMATION);
      Map<String, Object> failure = new LinkedHashMap<>();
      failure.put("schema", "karate-test-flow-failure/v1");
      failure.put("caseId", CASE_ID);
      failure.put("runId", RUN_ID);
      failure.put("classification", "product-defect-candidate");
      failure.put("origin", "formal");
      write(workspace.resolve("failures/" + RUN_ID + ".json"), pretty(failure));
   }

   public static byte[] mainFlowBytes() {
      try {
         return Files.readAllBytes(Workspace.open(projectRoot, MAIN_FLOW_ID)
            .resolve(FlowStore.FLOW_FILE));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   /** Mutates the persisted report content while keeping the path: review must become stale. */
   public static void changeReportBody(String analysisId) {
      Path report = reportPath(analysisId);
      Map<String, Object> document = parse(report);
      Map<String, Object> envelope = object(document.get("envelope"));
      envelope.put("version", "9.9.9-tampered");
      document.put("envelope", envelope);
      write(report, pretty(document));
   }

   public static Path reportPath(String analysisId) {
      return AnalysisReviewService.reportPath(projectRoot, analysisId);
   }

   /** The single report path in the installed project (fixtures create exactly one). */
   public static Path singleReportPath() {
      Path flows = projectRoot.resolve(Workspace.TEST_FLOWS_DIR);
      List<Path> reports = new ArrayList<>();
      try (var stream = Files.list(flows)) {
         for (Path flow : stream.filter(Files::isDirectory).toList()) {
            Path analysesDir = flow.resolve("analyses");
            if (!Files.isDirectory(analysesDir)) {
               continue;
            }
            try (var nested = Files.list(analysesDir)) {
               for (Path analysis : nested.filter(Files::isDirectory).toList()) {
                  Path report = analysis.resolve("report.json");
                  if (Files.isRegularFile(report, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                     reports.add(report);
                  }
               }
            }
         }
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
      if (reports.size() != 1) {
         throw new IllegalStateException("expected exactly one analysis report, found " + reports);
      }
      return reports.get(0);
   }

   public static EvidenceRef ref(String ref, String origin, String sha256, String runId,
                                 String analysisId, List<String> parents) {
      return new EvidenceRef(ref, origin, sha256, runId, analysisId, parents);
   }

   public static AnalysisEnvelope.LibraryMatch library(String libraryId, String libraryVersion,
                                                       String matchedEvidenceRef) {
      return new AnalysisEnvelope.LibraryMatch(libraryId, libraryVersion, matchedEvidenceRef);
   }

   public static Map<String, Object> evidence(String ref, String origin, String sha256,
                                              String runId, String analysisId,
                                              List<String> parents) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("ref", ref);
      value.put("origin", origin);
      if (sha256 != null) {
         value.put("sha256", sha256);
      }
      if (runId != null) {
         value.put("runId", runId);
      }
      if (analysisId != null) {
         value.put("analysisId", analysisId);
      }
      if (parents != null && !parents.isEmpty()) {
         value.put("parentEvidenceRefs", parents);
      }
      return value;
   }

   public static Map<String, Object> libraryMatch(String libraryId, String libraryVersion,
                                                  String matchedEvidenceRef) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("libraryId", libraryId);
      value.put("libraryVersion", libraryVersion);
      value.put("matchedEvidenceRef", matchedEvidenceRef);
      return value;
   }

   private static Map<String, Object> commonInputs(List<Map<String, Object>> evidence,
                                                    List<Map<String, Object>> libraryMatches) {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("verificationStatus", "insufficient_evidence");
      inputs.put("evidenceRefs", evidence);
      inputs.put("libraryMatches", libraryMatches);
      inputs.put("raw_log", "2026-11-11T10:00:00Z ERROR upstream timeout trace=TRACE-1");
      return inputs;
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> object(Object value) {
      return new LinkedHashMap<>((Map<String, Object>) value);
   }

   private static Map<String, Object> parse(Path path) {
      try {
         Object parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalStateException(path + " is not a JSON object");
         }
         Map<String, Object> values = new LinkedHashMap<>();
         map.forEach((key, value) -> values.put(String.valueOf(key), value));
         return values;
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static void write(Path path, byte[] bytes) {
      try {
         Files.write(path, bytes);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }
}
