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
 * Validates a candidate source against the exact approved expectation and criterion mapping.
 *
 * <p>A passing source has: every approved criterion anchored by a leaf {@code @req=ID/criterion}
 * tag (a bare parent never covers a criterion), the approved method/path/request evidence, the
 * approved status/business-code/body assertions, no invented observation, and stable scenario/
 * assertion ids. Weak status-only sources fail.</p>
 */
public final class ApprovedExpectationGuard {

   private static final Pattern STABLE_ID =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
   private static final Pattern REQUIREMENT_CRITERION =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*/[A-Za-z0-9][A-Za-z0-9._:-]*");

   private final ApiAssertionMapper mapper = new ApiAssertionMapper();

   public List<ValidationIssue> validate(CanonicalCase testCase, FeatureSource source,
                                         AssertionMapping mapping) {
      Objects.requireNonNull(testCase, "testCase");
      Objects.requireNonNull(source, "source");
      ApiAssertionMapper.ApprovedExpectation approved = mapper.approved(testCase);
      ApiAssertionMapper.SourceFacts facts = mapper.facts(source);
      List<ValidationIssue> issues = new ArrayList<>();

      validateMapping(approved, mapping, issues);
      validateAnchors(approved, facts, issues);
      validateRequest(approved, facts, issues);
      validateExpectations(approved, facts, issues);
      validateStrength(facts, issues);
      return List.copyOf(issues);
   }

   private void validateMapping(ApiAssertionMapper.ApprovedExpectation approved,
                                AssertionMapping mapping, List<ValidationIssue> issues) {
      if (mapping == null) {
         issues.add(ValidationIssue.of("assertion.mapping.required",
            "an assertion/criterion mapping is required"));
         return;
      }
      if (!isStable(mapping.assertionId())) {
         issues.add(ValidationIssue.of("assertion.id.invalid",
            "assertion id is not a stable source id: " + mapping.assertionId()));
      }
      if (!isStable(mapping.scenarioStableId())) {
         issues.add(ValidationIssue.of("scenario.id.invalid",
            "scenario id is not a stable source id: " + mapping.scenarioStableId()));
      }
      if (!approved.criteria().contains(mapping.requirementCriterion())
         || !REQUIREMENT_CRITERION.matcher(mapping.requirementCriterion()).matches()) {
         issues.add(ValidationIssue.of("requirement.criterion.unapproved",
            "mapping criterion is not an approved leaf criterion: "
               + mapping.requirementCriterion()));
      }
   }

   private void validateAnchors(ApiAssertionMapper.ApprovedExpectation approved,
                                ApiAssertionMapper.SourceFacts facts,
                                List<ValidationIssue> issues) {
      for (String bare : facts.bareCriteria()) {
         issues.add(ValidationIssue.of("requirement.criterion.anchor.required",
            "bare requirement parent '" + bare
               + "' does not anchor an approved acceptance criterion"));
      }
      if (approved.criteria().isEmpty()) {
         issues.add(ValidationIssue.of("requirement.criterion.anchor.required",
            "the approved case has no leaf requirement criterion"));
      }
      for (String criterion : approved.criteria()) {
         if (!facts.leafCriteria().contains(criterion)) {
            issues.add(ValidationIssue.of("requirement.criterion.anchor.required",
               "approved criterion has no leaf anchor: " + criterion));
         }
      }
   }

   private void validateRequest(ApiAssertionMapper.ApprovedExpectation approved,
                                ApiAssertionMapper.SourceFacts facts,
                                List<ValidationIssue> issues) {
      if (!approved.method().isBlank()) {
         if (facts.method().isBlank()) {
            issues.add(ValidationIssue.of("request.method.required",
               "the source has no approved method evidence (" + approved.method() + ")"));
         } else if (!approved.method().equalsIgnoreCase(facts.method())) {
            issues.add(ValidationIssue.of("request.method.mismatch",
               "source method " + facts.method() + " differs from approved "
                  + approved.method()));
         }
      }
      if (!approved.path().isBlank()) {
         if (facts.path().isBlank()) {
            issues.add(ValidationIssue.of("request.path.required",
               "the source has no approved path evidence (" + approved.path() + ")"));
         } else if (!approved.path().equals(facts.path())) {
            issues.add(ValidationIssue.of("request.path.mismatch",
               "source path " + facts.path() + " differs from approved " + approved.path()));
         }
      }
      if (!approved.requestBody().isBlank()) {
         if (facts.requestBody().isBlank()) {
            issues.add(ValidationIssue.of("request.body.required",
               "the source has no approved request-body evidence"));
         } else if (!approved.requestBody().equals(facts.requestBody())) {
            issues.add(ValidationIssue.of("request.body.mismatch",
               "source request body differs from the approved request evidence"));
         }
      }
   }

   private void validateExpectations(ApiAssertionMapper.ApprovedExpectation approved,
                                     ApiAssertionMapper.SourceFacts facts,
                                     List<ValidationIssue> issues) {
      if (approved.statuses().isEmpty()) {
         issues.add(ValidationIssue.of("expectation.status.required",
            "the approved case has no observable status expectation"));
      }
      for (Integer status : approved.statuses()) {
         if (!facts.statuses().contains(status)) {
            issues.add(ValidationIssue.of("expectation.status.required",
               "approved status assertion is missing: " + status));
         }
      }
      for (Integer status : facts.statuses()) {
         if (!approved.statuses().contains(status)) {
            issues.add(ValidationIssue.of("expectation.unapproved",
               "source asserts an unapproved status: " + status));
         }
      }

      if (approved.businessCodes().isEmpty()) {
         issues.add(ValidationIssue.of("expectation.businessCode.required",
            "the approved case has no business-code expectation"));
      }
      for (Integer code : approved.businessCodes()) {
         if (!facts.businessCodes().contains(code)) {
            issues.add(ValidationIssue.of("expectation.businessCode.required",
               "approved business-code assertion is missing: " + code));
         }
      }
      for (Integer code : facts.businessCodes()) {
         if (!approved.businessCodes().contains(code)) {
            issues.add(ValidationIssue.of("expectation.unapproved",
               "source asserts an unapproved business code: " + code));
         }
      }

      if (approved.bodyFields().isEmpty()) {
         issues.add(ValidationIssue.of("expectation.body.required",
            "the approved case has no observable body expectation"));
      }
      for (String field : approved.bodyFields()) {
         if (!facts.bodyFields().contains(field)) {
            issues.add(ValidationIssue.of("expectation.body.required",
               "approved body assertion is missing: " + field));
         }
      }
      for (String field : facts.bodyFields()) {
         if (!approved.bodyFields().contains(field)) {
            issues.add(ValidationIssue.of("expectation.unapproved",
               "source asserts an unapproved body field: " + field));
         }
      }
   }

   private void validateStrength(ApiAssertionMapper.SourceFacts facts,
                                 List<ValidationIssue> issues) {
      if (!facts.businessCodeAsserted()) {
         issues.add(ValidationIssue.of("assertion.weak",
            "status-only assertions do not verify the approved business code"));
      }
      if (!facts.bodyAsserted()) {
         issues.add(ValidationIssue.of("assertion.weak",
            "status-only assertions do not verify the approved response body"));
      }
   }

   private static boolean isStable(String value) {
      return value != null && STABLE_ID.matcher(value).matches();
   }

   static Set<String> codes(List<ValidationIssue> issues) {
      Set<String> codes = new LinkedHashSet<>();
      for (ValidationIssue issue : issues) {
         codes.add(issue.code());
      }
      return codes;
   }
}
