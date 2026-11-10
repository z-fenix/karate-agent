package io.karatelabs.ext.testflow.automation.api;

import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AssertionMapping;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validates a candidate source against the exact approved expectation and criterion mapping using
 * parsed Karate evidence only.
 *
 * <p>A passing source has: every approved criterion anchored by an exact leaf
 * {@code @req=ID/criterion} tag in the owning scenario (a bare parent never covers a criterion),
 * the approved method/path/request evidence on real steps, the approved literal status/business-
 * code/body assertions, no invented observation, and stable scenario/assertion ids that actually
 * occur in that scenario. Comments, print/no-op steps and tags outside the scenario never count.</p>
 */
public final class ApprovedExpectationGuard {

   private static final Pattern REQUIREMENT_CRITERION =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*/[A-Za-z0-9][A-Za-z0-9._:-]*");

   private final ApiAssertionMapper mapper = new ApiAssertionMapper();

   public List<ValidationIssue> validate(CanonicalCase testCase, FeatureSource source,
                                         AssertionMapping mapping) {
      Objects.requireNonNull(testCase, "testCase");
      Objects.requireNonNull(source, "source");
      ApiAssertionMapper.Inspection inspection = mapper.inspect(testCase, source);
      List<ValidationIssue> issues = new ArrayList<>(inspection.issues());

      if (mapping == null) {
         issues.add(ValidationIssue.of("assertion.mapping.required",
            "an assertion/criterion mapping is required"));
         return List.copyOf(issues);
      }
      boolean occurs = false;
      for (ApiAssertionMapper.ScenarioFacts facts : inspection.scenarios()) {
         if (Objects.equals(mapping.scenarioStableId(), facts.stableId())
            && facts.assertionIds().contains(mapping.assertionId())) {
            occurs = true;
            break;
         }
      }
      if (!occurs) {
         issues.add(ValidationIssue.of("assertion.mapping.unapproved",
            "the mapping does not occur in the owning source scenario: "
               + mapping.scenarioStableId() + " / " + mapping.assertionId()));
      }
      if (inspection.approved() == null
         || !inspection.approved().criteria().contains(mapping.requirementCriterion())
         || !REQUIREMENT_CRITERION.matcher(mapping.requirementCriterion()).matches()) {
         issues.add(ValidationIssue.of("requirement.criterion.unapproved",
            "mapping criterion is not an approved leaf criterion: "
               + mapping.requirementCriterion()));
      }
      return List.copyOf(deduplicate(issues));
   }

   private static List<ValidationIssue> deduplicate(List<ValidationIssue> issues) {
      Set<String> seen = new LinkedHashSet<>();
      List<ValidationIssue> unique = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         String key = issue.code() + "\u0000" + issue.path() + "\u0000" + issue.message();
         if (seen.add(key)) {
            unique.add(issue);
         }
      }
      return unique;
   }
}
