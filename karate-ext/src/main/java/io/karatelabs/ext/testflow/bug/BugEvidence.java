package io.karatelabs.ext.testflow.bug;

import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.diagnosis.FailureAnalysis;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Exact approved case, manifest, formal run and diagnosis evidence for one Bug draft decision.
 *
 * <p>The evidence bundle is a claim that the gate re-checks against the run evidence. Required
 * evidence entries use the exact {@code origin=formal_run} vocabulary from the QA contract, while
 * supplementary user/derived/library evidence retains its own origin. An authoring run, a
 * dry-run, a mock/model/oracle-only run, a historical red or an inconclusive diagnosis can never
 * be relabeled as formal product proof.</p>
 */
public record BugEvidence(
   String schema,
   CanonicalCase approvedCase,
   AutomationManifest manifest,
   RunEvidence formalRun,
   FailureAnalysis diagnosis,
   List<Evidence> evidence,
   AuxiliaryView auxiliary,
   String firstSeen,
   String lastSeen,
   List<String> regressionHistory,
   List<String> suppressionDisclosures,
   String automationReference
) {

   public static final String SCHEMA = "karate-test-flow-bug-evidence/v1";

   public static final String ORIGIN_FORMAL_RUN = "formal_run";
   public static final String ORIGIN_USER_SUPPLIED = "user_supplied";
   public static final String ORIGIN_DERIVED = "derived";
   public static final String ORIGIN_LIBRARY = "library";
   public static final Set<String> ORIGINS = Set.of(ORIGIN_FORMAL_RUN, ORIGIN_USER_SUPPLIED,
      ORIGIN_DERIVED, ORIGIN_LIBRARY);

   public static final String TYPE_APPROVED_EXPECTATION = "approved-expectation";
   public static final String TYPE_REAL_ACTUAL = "real-actual";
   public static final String TYPE_FAILED_ASSERTION = "failed-assertion";
   public static final String TYPE_TERMINAL_RUN = "terminal-run";
   public static final List<String> REQUIRED_EVIDENCE_TYPES = List.of(
      TYPE_APPROVED_EXPECTATION, TYPE_REAL_ACTUAL, TYPE_FAILED_ASSERTION, TYPE_TERMINAL_RUN);

   public BugEvidence {
      schema = required("schema", schema);
      if (!SCHEMA.equals(schema)) {
         throw new IllegalArgumentException("bug evidence schema must be " + SCHEMA);
      }
      approvedCase = Objects.requireNonNull(approvedCase, "approvedCase");
      manifest = Objects.requireNonNull(manifest, "manifest");
      formalRun = Objects.requireNonNull(formalRun, "formalRun");
      diagnosis = Objects.requireNonNull(diagnosis, "diagnosis");
      evidence = copyEvidence(evidence);
      auxiliary = auxiliary == null ? AuxiliaryView.empty() : auxiliary;
      firstSeen = text(firstSeen);
      lastSeen = text(lastSeen);
      regressionHistory = copy("regressionHistory", regressionHistory);
      suppressionDisclosures = copy("suppressionDisclosures", suppressionDisclosures);
      automationReference = text(automationReference);
   }

   public List<Evidence> requiredEvidence() {
      List<Evidence> required = new ArrayList<>();
      for (Evidence value : evidence) {
         if (isRequiredType(value.type())) {
            required.add(value);
         }
      }
      return List.copyOf(required);
   }

   public static boolean isRequiredType(String type) {
      return REQUIRED_EVIDENCE_TYPES.contains(type);
   }

   public static boolean isSupplementaryOrigin(String origin) {
      return ORIGIN_USER_SUPPLIED.equals(origin) || ORIGIN_DERIVED.equals(origin)
         || ORIGIN_LIBRARY.equals(origin);
   }

   /** One evidence reference with its own provenance; required entries must be formal_run. */
   public record Evidence(
      String evidenceId,
      String type,
      String origin,
      String runId,
      String relativePath,
      String sha256,
      String mediaType,
      String description
   ) {

      public Evidence {
         evidenceId = required("evidenceId", evidenceId);
         type = required("type", type);
         origin = required("origin", origin);
         runId = text(runId);
         relativePath = text(relativePath);
         sha256 = text(sha256);
         mediaType = text(mediaType);
         description = text(description);
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("evidenceId", evidenceId);
         value.put("type", type);
         value.put("origin", origin);
         value.put("runId", runId);
         value.put("relativePath", relativePath);
         value.put("sha256", sha256);
         value.put("mediaType", mediaType);
         value.put("description", description);
         return value;
      }
   }

   /**
    * Toolbox ten-section auxiliary analysis view. Hypotheses, historical Bug links and rule hits
    * stay here and never become the Bug's expected/actual/root-cause facts.
    */
   public record AuxiliaryView(
      String inputSummary,
      String phenomenon,
      List<String> impactedModules,
      List<String> logTroubleshooting,
      List<String> sqlTroubleshooting,
      List<String> historicalBugs,
      Map<String, String> regressionScope,
      String riskLevel,
      List<String> hypotheses,
      List<String> manualReviewChecklist
   ) {

      public AuxiliaryView {
         inputSummary = text(inputSummary);
         phenomenon = text(phenomenon);
         impactedModules = copy("impactedModules", impactedModules);
         logTroubleshooting = copy("logTroubleshooting", logTroubleshooting);
         sqlTroubleshooting = copy("sqlTroubleshooting", sqlTroubleshooting);
         historicalBugs = copy("historicalBugs", historicalBugs);
         Map<String, String> scope = new LinkedHashMap<>();
         if (regressionScope != null) {
            regressionScope.forEach((key, value) -> scope.put(text(key), text(value)));
         }
         regressionScope = Map.copyOf(scope);
         riskLevel = text(riskLevel);
         hypotheses = copy("hypotheses", hypotheses);
         manualReviewChecklist = copy("manualReviewChecklist", manualReviewChecklist);
      }

      public static AuxiliaryView empty() {
         return new AuxiliaryView("", "", List.of(), List.of(), List.of(), List.of(), Map.of(),
            "", List.of(), List.of());
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("inputSummary", inputSummary);
         value.put("phenomenon", phenomenon);
         value.put("impactedModules", impactedModules);
         value.put("logTroubleshooting", logTroubleshooting);
         value.put("sqlTroubleshooting", sqlTroubleshooting);
         value.put("historicalBugs", historicalBugs);
         value.put("regressionScope", regressionScope);
         value.put("riskLevel", riskLevel);
         value.put("hypotheses", hypotheses);
         value.put("manualReviewChecklist", manualReviewChecklist);
         return value;
      }
   }

   private static List<Evidence> copyEvidence(List<Evidence> values) {
      List<Evidence> copy = new ArrayList<>(Objects.requireNonNull(values, "evidence"));
      for (Evidence value : copy) {
         Objects.requireNonNull(value, "evidence must not contain null values");
      }
      return List.copyOf(copy);
   }

   private static List<String> copy(String name, List<String> values) {
      List<String> copy = new ArrayList<>(
         values == null ? List.of() : Objects.requireNonNull(values, name));
      for (String value : copy) {
         if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not contain blank values");
         }
      }
      return List.copyOf(copy);
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
      return value;
   }

   private static String text(String value) {
      return value == null ? "" : value;
   }
}
