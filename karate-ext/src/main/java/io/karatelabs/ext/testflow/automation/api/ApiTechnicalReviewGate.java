package io.karatelabs.ext.testflow.automation.api;

import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AssertionMapping;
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
 * <p>The review is deterministic and binds its verdict to the exact source bytes. It is not a
 * business approval and it never writes {@code 执行结果} or a {@code verified-green} claim. Task 4
 * can require the returned artifact (and its source digest) before marking an authored source
 * technically validated.</p>
 */
public final class ApiTechnicalReviewGate {

   public TechnicalReviewResult review(CanonicalCase testCase, FeatureSource source) {
      Objects.requireNonNull(testCase, "testCase");
      Objects.requireNonNull(source, "source");
      ApiAssertionMapper mapper = new ApiAssertionMapper();
      ApiAssertionMapper.SourceFacts facts = mapper.facts(source);
      List<ValidationIssue> issues = new ArrayList<>();

      if (!facts.featurePresent()) {
         issues.add(ValidationIssue.of("feature.required",
            "the candidate source has no Feature declaration"));
      }
      if (!facts.scenarioPresent()) {
         issues.add(ValidationIssue.of("scenario.required",
            "the candidate source has no Scenario declaration"));
      }
      if (!facts.editable()) {
         issues.add(ValidationIssue.of("source.uneditable",
            "the candidate source is not editable: " + source.notEditable()));
      }

      try {
         AssertionMapping mapping = mapper.primaryMapping(testCase, source);
         issues.addAll(new ApprovedExpectationGuard().validate(testCase, source, mapping));
      } catch (RuntimeException e) {
         issues.add(ValidationIssue.of("requirement.criterion.anchor.required",
            "the approved case has no usable leaf criterion mapping: " + e.getMessage()));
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
}
