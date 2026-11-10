package io.karatelabs.ext.testflow.automation.api;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

/**
 * Source-bound result of the built-in REST technical review.
 *
 * <p>{@code sourceDigest} is the SHA-256 of the exact final saved feature bytes. Task 4 may promote
 * the source to a technical validation only when {@link #passed()} is true and the digest still
 * matches the source it is about to validate. The artifact is deterministic (no timestamps), so a
 * changed source or a changed finding set changes the artifact hash.</p>
 */
public record TechnicalReviewResult(
   String schema,
   String caseId,
   String approvedCaseDigest,
   String sourceDigest,
   boolean passed,
   List<ValidationIssue> issues
) {

   public static final String SCHEMA = "karate-test-flow-api-technical-review/v1";
   public static final String REVIEW_DIRECTORY = "automation/reviews";

   private static final String DIGEST = "[0-9a-f]{64}";
   private static final String CASE_ID = "[A-Za-z0-9][A-Za-z0-9._-]{0,127}";

   public TechnicalReviewResult {
      if (!SCHEMA.equals(schema)) {
         throw new IllegalArgumentException("review schema must be " + SCHEMA);
      }
      if (caseId == null || !caseId.matches(CASE_ID)) {
         throw new IllegalArgumentException("review caseId is not a safe stable id: " + caseId);
      }
      requireDigest("approvedCaseDigest", approvedCaseDigest);
      requireDigest("sourceDigest", sourceDigest);
      List<ValidationIssue> copy = new ArrayList<>(
         Objects.requireNonNull(issues, "issues"));
      copy.sort(Comparator.comparing(ValidationIssue::code)
         .thenComparing(ValidationIssue::message));
      issues = List.copyOf(copy);
   }

   /** True only for a passing review of exactly this source digest. */
   public boolean covers(String expectedSourceDigest) {
      return passed && sourceDigest.equals(expectedSourceDigest);
   }

   public String reviewArtifactPath() {
      return REVIEW_DIRECTORY + "/" + caseId + "-technical-review.json";
   }

   /** Deterministic JSON artifact that records the exact review and source binding. */
   public byte[] artifactBytes() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("schema", schema);
      value.put("caseId", caseId);
      value.put("approvedCaseDigest", approvedCaseDigest);
      value.put("sourceDigest", sourceDigest);
      value.put("passed", passed);
      List<Map<String, Object>> reviewIssues = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         Map<String, Object> entry = new LinkedHashMap<>();
         entry.put("code", issue.code());
         if (issue.path() != null) {
            entry.put("path", issue.path());
         }
         entry.put("message", issue.message());
         reviewIssues.add(entry);
      }
      value.put("issues", reviewIssues);
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   /** Persists the artifact atomically under the flow workspace review directory. */
   public ArtifactRef persist(Workspace workspace) {
      Objects.requireNonNull(workspace, "workspace");
      return workspace.replaceAtomic(reviewArtifactPath(), artifactBytes());
   }

   private static void requireDigest(String name, String value) {
      if (value == null || !value.matches(DIGEST)) {
         throw new IllegalArgumentException(name
            + " must be 64 lowercase hexadecimal characters");
      }
   }

   /** Stable issue codes for callers that must gate on a specific failure. */
   public static TreeSet<String> codes(List<ValidationIssue> issues) {
      TreeSet<String> codes = new TreeSet<>();
      for (ValidationIssue issue : issues) {
         codes.add(issue.code());
      }
      return codes;
   }
}
