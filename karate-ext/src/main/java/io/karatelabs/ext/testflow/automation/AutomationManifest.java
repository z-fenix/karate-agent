package io.karatelabs.ext.testflow.automation;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Automation manifest for one approved case.
 *
 * <p>The first twelve components are the definition of the implemented automation unit:
 * {@code caseId, approvedCaseDigest, scriptRef, scenarioStableIds, requirementCriteria,
 * assertionIds, sourceDigest, automationStatus, technicalValidation, evidenceRef, authoringRunIds,
 * limitations}. {@code runProjection} is a separate, versioned sidecar: run ids and latest-run
 * projections live there and never become part of the approved case identity or definition
 * digest.</p>
 *
 * <p>{@code automationStatus} uses exactly the QA contract states {@code not_implemented},
 * {@code implemented} and {@code verified}. {@code technicalValidation} uses the exact seven
 * wire states from the design. They are deliberately not interchangeable: a
 * {@code validated-product-red} script is {@code implemented}, never {@code verified}.</p>
 */
public record AutomationManifest(
   String caseId,
   String approvedCaseDigest,
   String scriptRef,
   List<String> scenarioStableIds,
   List<String> requirementCriteria,
   List<String> assertionIds,
   String sourceDigest,
   String automationStatus,
   String technicalValidation,
   String evidenceRef,
   List<String> authoringRunIds,
   List<String> limitations,
   RunProjection runProjection
) {

   public static final String NOT_IMPLEMENTED = "not_implemented";
   public static final String IMPLEMENTED = "implemented";
   public static final String VERIFIED = "verified";
   public static final Set<String> AUTOMATION_STATUSES = Set.of(
      NOT_IMPLEMENTED, IMPLEMENTED, VERIFIED);

   public static final String VERIFIED_GREEN = "verified-green";
   public static final String VALIDATED_PRODUCT_RED = "validated-product-red";
   public static final String AUTOMATION_DEFECT = "automation-defect";
   public static final String ENVIRONMENT_BLOCKER = "environment-blocker";
   public static final String REQUIREMENTS_REVIEW_REQUIRED = "requirements-review-required";
   public static final String INCONCLUSIVE = "inconclusive";
   public static final String NOT_VALIDATED = "not-validated";
   public static final Set<String> TECHNICAL_VALIDATIONS = Set.of(
      VERIFIED_GREEN, VALIDATED_PRODUCT_RED, AUTOMATION_DEFECT, ENVIRONMENT_BLOCKER,
      REQUIREMENTS_REVIEW_REQUIRED, INCONCLUSIVE, NOT_VALIDATED);

   public static final String RUN_PROJECTION_SCHEMA =
      "karate-test-flow-automation-run-projection/v1";

   private static final String DIGEST = "[0-9a-f]{64}";

   public AutomationManifest {
      caseId = required("caseId", caseId);
      approvedCaseDigest = digest("approvedCaseDigest", approvedCaseDigest, false);
      scriptRef = nullableText(scriptRef);
      scenarioStableIds = copy("scenarioStableIds", scenarioStableIds);
      requirementCriteria = copy("requirementCriteria", requirementCriteria);
      assertionIds = copy("assertionIds", assertionIds);
      sourceDigest = digest("sourceDigest", sourceDigest, true);
      automationStatus = member("automationStatus", automationStatus, AUTOMATION_STATUSES);
      technicalValidation = member("technicalValidation", technicalValidation,
         TECHNICAL_VALIDATIONS);
      evidenceRef = nullableText(evidenceRef);
      authoringRunIds = copy("authoringRunIds", authoringRunIds);
      limitations = copy("limitations", limitations);
      runProjection = Objects.requireNonNull(runProjection, "runProjection");
   }

   public AutomationManifest withApprovedCaseDigest(String value) {
      return new AutomationManifest(caseId, value, scriptRef, scenarioStableIds,
         requirementCriteria, assertionIds, sourceDigest, automationStatus, technicalValidation,
         evidenceRef, authoringRunIds, limitations, runProjection);
   }

   public AutomationManifest withScriptRef(String value) {
      return new AutomationManifest(caseId, approvedCaseDigest, value, scenarioStableIds,
         requirementCriteria, assertionIds, sourceDigest, automationStatus, technicalValidation,
         evidenceRef, authoringRunIds, limitations, runProjection);
   }

   public AutomationManifest withScenarioStableIds(List<String> value) {
      return new AutomationManifest(caseId, approvedCaseDigest, scriptRef, value,
         requirementCriteria, assertionIds, sourceDigest, automationStatus, technicalValidation,
         evidenceRef, authoringRunIds, limitations, runProjection);
   }

   public AutomationManifest withRequirementCriteria(List<String> value) {
      return new AutomationManifest(caseId, approvedCaseDigest, scriptRef, scenarioStableIds,
         value, assertionIds, sourceDigest, automationStatus, technicalValidation, evidenceRef,
         authoringRunIds, limitations, runProjection);
   }

   public AutomationManifest withAssertionIds(List<String> value) {
      return new AutomationManifest(caseId, approvedCaseDigest, scriptRef, scenarioStableIds,
         requirementCriteria, value, sourceDigest, automationStatus, technicalValidation,
         evidenceRef, authoringRunIds, limitations, runProjection);
   }

   public AutomationManifest withSourceDigest(String value) {
      return new AutomationManifest(caseId, approvedCaseDigest, scriptRef, scenarioStableIds,
         requirementCriteria, assertionIds, value, automationStatus, technicalValidation,
         evidenceRef, authoringRunIds, limitations, runProjection);
   }

   public AutomationManifest withAutomationStatus(String value) {
      return new AutomationManifest(caseId, approvedCaseDigest, scriptRef, scenarioStableIds,
         requirementCriteria, assertionIds, sourceDigest, value, technicalValidation, evidenceRef,
         authoringRunIds, limitations, runProjection);
   }

   public AutomationManifest withTechnicalValidation(String value) {
      return new AutomationManifest(caseId, approvedCaseDigest, scriptRef, scenarioStableIds,
         requirementCriteria, assertionIds, sourceDigest, automationStatus, value, evidenceRef,
         authoringRunIds, limitations, runProjection);
   }

   public AutomationManifest withEvidenceRef(String value) {
      return new AutomationManifest(caseId, approvedCaseDigest, scriptRef, scenarioStableIds,
         requirementCriteria, assertionIds, sourceDigest, automationStatus, technicalValidation,
         value, authoringRunIds, limitations, runProjection);
   }

   public AutomationManifest withAuthoringRunIds(List<String> value) {
      return new AutomationManifest(caseId, approvedCaseDigest, scriptRef, scenarioStableIds,
         requirementCriteria, assertionIds, sourceDigest, automationStatus, technicalValidation,
         evidenceRef, value, limitations, runProjection);
   }

   public AutomationManifest withLimitations(List<String> value) {
      return new AutomationManifest(caseId, approvedCaseDigest, scriptRef, scenarioStableIds,
         requirementCriteria, assertionIds, sourceDigest, automationStatus, technicalValidation,
         evidenceRef, authoringRunIds, value, runProjection);
   }

   public AutomationManifest withRunProjection(RunProjection value) {
      return new AutomationManifest(caseId, approvedCaseDigest, scriptRef, scenarioStableIds,
         requirementCriteria, assertionIds, sourceDigest, automationStatus, technicalValidation,
         evidenceRef, authoringRunIds, limitations, value);
   }

   /**
    * Deterministic approved-case definition digest. It mirrors the T definition content: execution
    * results and the automation execution projection ({@code status}, {@code script_ref},
    * {@code evidence_ref}) are excluded, so a run or sidecar update cannot appear to alter the
    * approved case.
    */
   public static String caseDigest(CanonicalCase testCase) {
      Objects.requireNonNull(testCase, "testCase");
      Map<String, Object> definition = new LinkedHashMap<>();
      definition.put("caseId", testCase.caseId());
      definition.put("module", testCase.module());
      definition.put("title", testCase.title());
      definition.put("preconditions", testCase.preconditions());
      definition.put("steps", testCase.steps());
      definition.put("expectedResult", testCase.expectedResult());
      definition.put("priority", testCase.priority());
      definition.put("caseSet", testCase.caseSet());
      if (testCase.gap() != null) {
         definition.put("gap", testCase.gap());
      }
      definition.put("metadata", definitionMetadata(testCase.metadata()));
      return Sha256.a(canonicalJson(definition));
   }

   /** Baseline manifest for an eligible case, before authoring has produced a verified source. */
   public static AutomationManifest forCase(CanonicalCase testCase) {
      Objects.requireNonNull(testCase, "testCase");
      Map<String, Object> automation = testCase.metadataMap("automation");
      String scriptRef = text(automation.get("script_ref"));
      String evidenceRef = text(automation.get("evidence_ref"));
      String status = scriptRef.isBlank() ? NOT_IMPLEMENTED : IMPLEMENTED;
      return new AutomationManifest(testCase.caseId(), caseDigest(testCase), scriptRef, List.of(),
         testCase.metadataStrings("requirementCriteria"), List.of(), "", status, NOT_VALIDATED,
         evidenceRef, List.of(), List.of(), RunProjection.empty());
   }

   /** Unimplemented manifest for an unroutable case. The reason is a limitation, never a pass. */
   public static AutomationManifest notImplemented(CanonicalCase testCase, String limitation) {
      Objects.requireNonNull(testCase, "testCase");
      List<String> limitations = limitation == null || limitation.isBlank()
         ? List.of() : List.of(limitation);
      return new AutomationManifest(testCase.caseId(), caseDigest(testCase), "", List.of(),
         testCase.metadataStrings("requirementCriteria"), List.of(), "", NOT_IMPLEMENTED,
         NOT_VALIDATED, "", List.of(), limitations, RunProjection.empty());
   }

   private static Map<String, Object> definitionMetadata(Map<String, Object> metadata) {
      Map<String, Object> copy = new LinkedHashMap<>(metadata);
      Object automation = copy.get("automation");
      if (automation instanceof Map<?, ?> map) {
         Map<String, Object> projection = new LinkedHashMap<>();
         copyIfPresent(map, "candidate", projection);
         copyIfPresent(map, "layer", projection);
         copyIfPresent(map, "reason", projection);
         copy.put("automation", projection);
      }
      return copy;
   }

   private static void copyIfPresent(Map<?, ?> source, String key, Map<String, Object> target) {
      Object value = source.get(key);
      if (value != null) {
         target.put(key, value);
      }
   }

   private static String canonicalJson(Object value) {
      StringBuilder out = new StringBuilder();
      canonical(value, out);
      return out.toString();
   }

   private static void canonical(Object value, StringBuilder out) {
      if (value == null) {
         out.append("null");
      } else if (value instanceof String text) {
         out.append('"').append(Json.escape(text)).append('"');
      } else if (value instanceof Boolean || value instanceof Number) {
         out.append(value);
      } else if (value instanceof Map<?, ?> map) {
         out.append('{');
         boolean first = true;
         for (String key : new TreeSet<>(stringKeys(map))) {
            if (!first) {
               out.append(',');
            }
            first = false;
            out.append('"').append(Json.escape(key)).append("\":");
            canonical(map.get(key), out);
         }
         out.append('}');
      } else if (value instanceof List<?> list) {
         out.append('[');
         boolean first = true;
         for (Object element : list) {
            if (!first) {
               out.append(',');
            }
            first = false;
            canonical(element, out);
         }
         out.append(']');
      } else {
         out.append('"').append(Json.escape(String.valueOf(value))).append('"');
      }
   }

   private static Set<String> stringKeys(Map<?, ?> map) {
      Set<String> keys = new TreeSet<>();
      for (Object key : map.keySet()) {
         keys.add(String.valueOf(key));
      }
      return keys;
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
      return value;
   }

   private static String nullableText(String value) {
      return value == null ? "" : value;
   }

   private static String text(Object value) {
      return value instanceof String text ? text : "";
   }

   private static String digest(String name, String value, boolean blankAllowed) {
      if (value == null || value.isEmpty()) {
         if (blankAllowed) {
            return "";
         }
         throw new IllegalArgumentException(name + " must be 64 lowercase hexadecimal characters");
      }
      if (!value.matches(DIGEST)) {
         throw new IllegalArgumentException(name + " must be 64 lowercase hexadecimal characters");
      }
      return value;
   }

   private static String member(String name, String value, Set<String> allowed) {
      if (value == null || !allowed.contains(value)) {
         throw new IllegalArgumentException(name + " must be one of " + new TreeSet<>(allowed));
      }
      return value;
   }

   private static List<String> copy(String name, List<String> values) {
      List<String> copy = new ArrayList<>(Objects.requireNonNull(values, name));
      for (String value : copy) {
         if (value == null) {
            throw new IllegalArgumentException(name + " must not contain null values");
         }
      }
      return List.copyOf(copy);
   }

   /**
    * Versioned sidecar for execution/run projections. It deliberately has its own schema so run
    * ids, latest-run status and evidence references can change without rewriting the approved
    * case or the automation definition.
    */
   public record RunProjection(
      String schema,
      String latestRunId,
      String runType,
      String status,
      String sourceDigest,
      String evidenceRef,
      List<String> runIds
   ) {

      public RunProjection {
         if (!RUN_PROJECTION_SCHEMA.equals(schema)) {
            throw new IllegalArgumentException(
               "run projection schema must be " + RUN_PROJECTION_SCHEMA);
         }
         latestRunId = nullableText(latestRunId);
         runType = nullableText(runType);
         status = nullableText(status);
         sourceDigest = nullableText(sourceDigest);
         if (!sourceDigest.isEmpty() && !sourceDigest.matches(DIGEST)) {
            throw new IllegalArgumentException(
               "sourceDigest must be 64 lowercase hexadecimal characters");
         }
         evidenceRef = nullableText(evidenceRef);
         List<String> copy = new ArrayList<>(Objects.requireNonNull(runIds, "runIds"));
         for (String runId : copy) {
            if (runId == null) {
               throw new IllegalArgumentException("runIds must not contain null values");
            }
         }
         runIds = List.copyOf(copy);
      }

      public static RunProjection empty() {
         return new RunProjection(RUN_PROJECTION_SCHEMA, "", "", "", "", "", List.of());
      }
   }
}
