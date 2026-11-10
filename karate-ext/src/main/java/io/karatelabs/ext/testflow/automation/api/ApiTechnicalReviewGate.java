package io.karatelabs.ext.testflow.automation.api;

import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Built-in technical review gate for a REST candidate source.
 *
 * <p>The review is deterministic, parsed-model based and binds its verdict to the exact source
 * bytes. Comments, no-op steps and tags outside the owning scenario cannot satisfy an approved
 * oracle. It is not a business approval and never writes {@code 执行结果} or a
 * {@code verified-green} claim. Task 4 can require the returned artifact (and its source digest)
 * before marking an authored source technically validated.</p>
 */
public final class ApiTechnicalReviewGate {

   public TechnicalReviewResult review(CanonicalCase testCase, FeatureSource source) {
      Objects.requireNonNull(testCase, "testCase");
      Objects.requireNonNull(source, "source");
      List<ValidationIssue> issues = new ArrayList<>();
      try {
         ApiAssertionMapper.Inspection inspection = new ApiAssertionMapper()
            .inspect(testCase, source);
         issues.addAll(inspection.issues());
         if (!inspection.featurePresent()) {
            issues.add(ValidationIssue.of("feature.required",
               "the candidate source has no parsed Feature declaration"));
         }
      } catch (RuntimeException e) {
         issues.add(ValidationIssue.of("source.parse.error",
            "the candidate source could not be parsed safely: " + message(e)));
      }
      List<ValidationIssue> unique = deduplicate(issues);
      return new TechnicalReviewResult(TechnicalReviewResult.SCHEMA, testCase.caseId(),
         AutomationManifest.caseDigest(testCase), source.version(), unique.isEmpty(), unique);
   }

   private static List<ValidationIssue> deduplicate(List<ValidationIssue> issues) {
      Map<String, ValidationIssue> unique = new LinkedHashMap<>();
      for (ValidationIssue issue : issues) {
         String key = issue.code() + "\u0000" + issue.path() + "\u0000" + issue.message();
         unique.putIfAbsent(key, issue);
      }
      return List.copyOf(unique.values());
   }

   private static String message(Throwable throwable) {
      String message = throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable.getClass().getSimpleName() : message;
   }
}
