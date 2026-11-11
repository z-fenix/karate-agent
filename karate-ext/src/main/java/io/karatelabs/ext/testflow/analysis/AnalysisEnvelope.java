package io.karatelabs.ext.testflow.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The stable common envelope shared by every auxiliary toolbox analysis (§9.10).
 *
 * <p>The envelope is deliberately workflow-agnostic. An analysis has exactly one
 * {@link AnalysisKind}; standalone analyses carry null approval/run references and an empty case
 * list, while formal-failure-triggered analyses bind the real run/case and keep each evidence
 * item's own origin. Workflow-specific typed projections are added by later tasks and must not
 * change these provenance or review semantics.</p>
 */
public record AnalysisEnvelope(
   AnalysisKind workflow,
   String workflowVersion,
   String requirementApprovalRef,
   String testApprovalRef,
   String runId,
   List<String> caseIds,
   String environment,
   String version,
   String triggerOrigin,
   List<EvidenceRef> evidenceRefs,
   String verificationStatus,
   List<LibraryMatch> libraryMatches,
   String reviewStatus,
   String reviewerRef
) {

   public static final String TRIGGER_FORMAL_RUN = "formal_run";
   public static final String TRIGGER_USER_SUPPLIED = "user_supplied";

   public static final String VERIFICATION_OBSERVED = "observed";
   public static final String VERIFICATION_INFERRED = "inferred";
   public static final String VERIFICATION_PENDING = "pending_verification";
   public static final String VERIFICATION_INSUFFICIENT = "insufficient_evidence";

   public static final List<String> VERIFICATION_STATUSES = List.of(
      VERIFICATION_OBSERVED, VERIFICATION_INFERRED, VERIFICATION_PENDING,
      VERIFICATION_INSUFFICIENT);

   public static final String REVIEW_UNREVIEWED = "unreviewed";
   public static final String REVIEW_REVIEWED = "reviewed";

   public static final List<String> REVIEW_STATUSES = List.of(REVIEW_UNREVIEWED, REVIEW_REVIEWED);

   public AnalysisEnvelope {
      Objects.requireNonNull(workflow, "workflow");
      caseIds = caseIds == null ? List.of() : List.copyOf(caseIds);
      evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
      libraryMatches = libraryMatches == null ? List.of() : List.copyOf(libraryMatches);
   }

   /** Returns the evidence item with the exact {@code ref}, or {@code null}. */
   public EvidenceRef evidence(String ref) {
      if (ref == null) {
         return null;
      }
      for (EvidenceRef evidence : evidenceRefs) {
         if (ref.equals(evidence.ref())) {
            return evidence;
         }
      }
      return null;
   }

   public Map<String, Object> toMap() {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("workflow", workflow.wireName());
      map.put("workflowVersion", workflowVersion);
      map.put("requirementApprovalRef", requirementApprovalRef);
      map.put("testApprovalRef", testApprovalRef);
      map.put("runId", runId);
      map.put("caseIds", caseIds);
      map.put("environment", environment);
      map.put("version", version);
      map.put("triggerOrigin", triggerOrigin);
      List<Map<String, Object>> evidence = new ArrayList<>();
      for (EvidenceRef value : evidenceRefs) {
         evidence.add(value.toMap());
      }
      map.put("evidenceRefs", evidence);
      map.put("verificationStatus", verificationStatus);
      List<Map<String, Object>> libraries = new ArrayList<>();
      for (LibraryMatch value : libraryMatches) {
         libraries.add(value.toMap());
      }
      map.put("libraryMatches", libraries);
      map.put("reviewStatus", reviewStatus);
      map.put("reviewerRef", reviewerRef);
      return map;
   }

   public static AnalysisEnvelope fromMap(Map<String, Object> map) {
      Objects.requireNonNull(map, "map");
      List<EvidenceRef> evidence = new ArrayList<>();
      for (Map<String, Object> row : objects(map.get("evidenceRefs"))) {
         evidence.add(EvidenceRef.fromMap(row));
      }
      List<LibraryMatch> libraries = new ArrayList<>();
      for (Map<String, Object> row : objects(map.get("libraryMatches"))) {
         libraries.add(LibraryMatch.fromMap(row));
      }
      return new AnalysisEnvelope(
         AnalysisKind.fromWire(string(map.get("workflow"))),
         string(map.get("workflowVersion")),
         string(map.get("requirementApprovalRef")),
         string(map.get("testApprovalRef")),
         string(map.get("runId")),
         strings(map.get("caseIds")),
         string(map.get("environment")),
         string(map.get("version")),
         string(map.get("triggerOrigin")),
         evidence,
         string(map.get("verificationStatus")),
         libraries,
         string(map.get("reviewStatus")),
         string(map.get("reviewerRef")));
   }

   /**
    * A versioned rule-library hit. It records the rule ID/version and the evidence it matched so
    * it can never be copied as a current fact.
    */
   public record LibraryMatch(
      String libraryId,
      String libraryVersion,
      String matchedEvidenceRef
   ) {
      public Map<String, Object> toMap() {
         Map<String, Object> map = new LinkedHashMap<>();
         map.put("libraryId", libraryId);
         map.put("libraryVersion", libraryVersion);
         map.put("matchedEvidenceRef", matchedEvidenceRef);
         return map;
      }

      public static LibraryMatch fromMap(Map<String, Object> map) {
         return new LibraryMatch(string(map.get("libraryId")),
            string(map.get("libraryVersion")), string(map.get("matchedEvidenceRef")));
      }
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static List<String> strings(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<String> values = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof String text) {
            values.add(text);
         }
      }
      return values;
   }

   private static List<Map<String, Object>> objects(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<Map<String, Object>> values = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put(String.valueOf(key), item));
            values.add(copy);
         }
      }
      return values;
   }
}
