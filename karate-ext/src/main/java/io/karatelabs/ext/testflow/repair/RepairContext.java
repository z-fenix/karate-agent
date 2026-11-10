package io.karatelabs.ext.testflow.repair;

import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.diagnosis.FailureClassification;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Approved protected semantics for one bounded repair.
 *
 * <p>Every value is a read-only projection of the current T-approved case and execution policy.
 * Repair may not change any of them: request/response literals, assertion identity, requirement
 * anchors, scenario/case ids and the execution policy are inputs, never repair outputs. A change
 * that requires them returns to R/T.</p>
 */
public record RepairContext(
   String caseId,
   String scriptRef,
   String channelId,
   String phase,
   FailureClassification diagnosis,
   List<String> approvedScenarioIds,
   List<String> approvedAssertionIds,
   List<String> approvedRequirementCriteria,
   String approvedCaseDigest,
   String sourceDigest,
   CaseApprovalRequest.ExecutionPolicy executionPolicy
) {

   public static final String REST_API = "rest-api";
   public static final String WEB_BROWSER = "web-browser";
   public static final Set<String> CHANNELS = Set.of(REST_API, WEB_BROWSER);

   public static final String PHASE_AUTHORING = "authoring";
   public static final String PHASE_FORMAL = "formal";
   public static final Set<String> PHASES = Set.of(PHASE_AUTHORING, PHASE_FORMAL);

   private static final String DIGEST = "[0-9a-f]{64}";

   public RepairContext {
      caseId = required("caseId", caseId);
      scriptRef = required("scriptRef", scriptRef);
      channelId = required("channelId", channelId);
      if (phase == null || !PHASES.contains(phase)) {
         throw new IllegalArgumentException("phase must be one of " + PHASES);
      }
      diagnosis = Objects.requireNonNull(diagnosis, "diagnosis");
      approvedScenarioIds = copy("approvedScenarioIds", approvedScenarioIds);
      approvedAssertionIds = copy("approvedAssertionIds", approvedAssertionIds);
      approvedRequirementCriteria = copy("approvedRequirementCriteria",
         approvedRequirementCriteria);
      approvedCaseDigest = digest("approvedCaseDigest", approvedCaseDigest);
      sourceDigest = digest("sourceDigest", sourceDigest);
      executionPolicy = Objects.requireNonNull(executionPolicy, "executionPolicy");
   }

   public boolean rest() {
      return REST_API.equals(channelId);
   }

   public boolean web() {
      return WEB_BROWSER.equals(channelId);
   }

   public int maxRepairs() {
      return executionPolicy.maxRepairs();
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
      return value;
   }

   private static String digest(String name, String value) {
      if (value == null || !value.matches(DIGEST)) {
         throw new IllegalArgumentException(name + " must be 64 lowercase hexadecimal characters");
      }
      return value;
   }

   private static List<String> copy(String name, List<String> values) {
      List<String> copy = new ArrayList<>(Objects.requireNonNull(values, name));
      for (String value : copy) {
         if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not contain blank values");
         }
      }
      return List.copyOf(copy);
   }
}
