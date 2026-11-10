package io.karatelabs.ext.testflow.automation.api;

import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AssertionMapping;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic bridge from the approved canonical case to stable source mappings.
 *
 * <p>The approved case is the only source of business expectations. A candidate feature may
 * repeat approved observations but it cannot add a status, business code, body field, method,
 * path or request that the approved definition does not contain. Imported assets are therefore
 * evidence, never approval.</p>
 */
public final class ApiAssertionMapper {

   private static final Pattern METHOD_PATH = Pattern.compile(
      "(?i)\\b(GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS)\\s+([^\\s，,;；]+)");
   private static final Pattern APPROVED_STATUS = Pattern.compile(
      "(?i)(?:response[._-]?)?(?:status|状态码|响应状态|http status)[\"']?\\s*[:=]?\\s*"
         + "([1-5]\\d{2})\\b");
   private static final Pattern APPROVED_BUSINESS_CODE = Pattern.compile(
      "(?i)(?:response[._-]?)?(?:business[._-]?code|biz[._-]?code|业务码|业务代码|返回码|响应码)"
         + "[\"']?\\s*[:=]?\\s*(-?\\d+)\\b");
   private static final Pattern APPROVED_BODY_FIELD = Pattern.compile(
      "(?i)(?:body|response body|响应体)[\\s.:=]*([A-Za-z_][A-Za-z0-9_]*)");
   private static final Pattern APPROVED_REQUEST_BODY = Pattern.compile(
      "(?is)(?:request\\s+body|请求体)\\s*[:=]?\\s*(\\{.*?\\})");
   private static final Pattern RESPONSE_FIELD = Pattern.compile(
      "(?i)\\bresponse(?:\\.body)?\\.([A-Za-z_][A-Za-z0-9_]*)");

   private static final Pattern FACT_METHOD = Pattern.compile(
      "(?i)\\bmethod\\s+(get|post|put|patch|delete|head|options)\\b");
   private static final Pattern FACT_PATH = Pattern.compile(
      "(?im)\\b(?:url|path)\\s+['\"]?([^'\"\\s]+)");
   private static final Pattern FACT_STATUS = Pattern.compile(
      "(?i)\\b(?:response[._-]?)?status[\"']?\\s*(?:==|=|:)?\\s*([1-5]\\d{2})\\b");
   private static final Pattern FACT_BUSINESS_CODE = Pattern.compile(
      "(?i)\\b(?:response[._-]?)?(?:business[._-]?code|biz[._-]?code|code|业务码|返回码|响应码)"
         + "[\"']?\\s*(?:==|=|:)?\\s*(-?\\d+)\\b");
   private static final Pattern FACT_REQUEST = Pattern.compile("(?is)\\brequest\\s+(\\{)");

   private static final Set<String> NON_BODY_FIELDS = Set.of(
      "code", "body", "status", "response", "headers");

   private static final Pattern STABLE_ID =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
   private static final Pattern REQUIREMENT_PARENT =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
   private static final Pattern REQUIREMENT_CRITERION =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*/[A-Za-z0-9][A-Za-z0-9._:-]*");

   /** One approved observable expectation set. */
   record ApprovedExpectation(String method, String path, String requestBody,
                              Set<Integer> statuses, Set<Integer> businessCodes,
                              Set<String> bodyFields, List<String> criteria) {
   }

   /** Facts extracted from a candidate source; never trusted as approval. */
   record SourceFacts(String text, boolean featurePresent, boolean scenarioPresent,
                      boolean editable, String method, String path, String requestBody,
                      Set<Integer> statuses, Set<Integer> businessCodes, Set<String> bodyFields,
                      Set<String> leafCriteria, Set<String> bareCriteria,
                      List<String> scenarioIds, List<String> assertionIds,
                      boolean businessCodeAsserted, boolean bodyAsserted) {
   }

   /**
    * Maps the approved case to its primary stable assertion. Throws
    * {@link UnapprovedExpectationException} when the candidate adds an expectation that is not in
    * the approved definition.
    */
   public AssertionMapping map(CanonicalCase testCase, FeatureSource source) {
      Objects.requireNonNull(testCase, "testCase");
      Objects.requireNonNull(source, "source");
      ApprovedExpectation approved = approved(testCase);
      SourceFacts facts = facts(source);
      List<String> unapproved = unapproved(approved, facts);
      if (!unapproved.isEmpty()) {
         throw new UnapprovedExpectationException(
            "candidate REST source asserts expectations that are not approved: "
               + String.join(", ", unapproved), unapproved);
      }
      return primaryMapping(testCase, facts, approved);
   }

   /** Primary mapping without the imported-expectation check; used by guards/reviews. */
   AssertionMapping primaryMapping(CanonicalCase testCase, FeatureSource source) {
      Objects.requireNonNull(testCase, "testCase");
      Objects.requireNonNull(source, "source");
      return primaryMapping(testCase, facts(source), approved(testCase));
   }

   private AssertionMapping primaryMapping(CanonicalCase testCase, SourceFacts facts,
                                           ApprovedExpectation approved) {
      if (approved.criteria().isEmpty()) {
         throw new IllegalArgumentException(
            "the approved case has no leaf requirement criterion to anchor: "
               + testCase.caseId());
      }
      String scenarioId = facts.scenarioIds().isEmpty()
         ? stableId(testCase.caseId() + "-main") : facts.scenarioIds().get(0);
      String assertionId = facts.assertionIds().isEmpty()
         ? stableId(testCase.caseId() + "-A1") : facts.assertionIds().get(0);
      String criterion = approved.criteria().get(0);
      if (!facts.leafCriteria().isEmpty()) {
         for (String candidate : approved.criteria()) {
            if (facts.leafCriteria().contains(candidate)) {
               criterion = candidate;
               break;
            }
         }
      }
      return new AssertionMapping(assertionId, scenarioId, criterion);
   }

   /** All stable scenario ids in source order, with a deterministic fallback. */
   List<String> scenarioStableIds(CanonicalCase testCase, FeatureSource source) {
      SourceFacts facts = facts(source);
      if (!facts.scenarioIds().isEmpty()) {
         return facts.scenarioIds();
      }
      return List.of(stableId(testCase.caseId() + "-main"));
   }

   /** All stable assertion ids in source order, with a deterministic approved fallback. */
   List<String> assertionIds(CanonicalCase testCase, FeatureSource source) {
      SourceFacts facts = facts(source);
      if (!facts.assertionIds().isEmpty()) {
         return facts.assertionIds();
      }
      ApprovedExpectation approved = approved(testCase);
      List<String> ids = new ArrayList<>();
      int count = Math.max(1, approved.statuses().size() + approved.businessCodes().size()
         + approved.bodyFields().size());
      for (int index = 1; index <= count; index++) {
         ids.add(stableId(testCase.caseId() + "-A" + index));
      }
      return List.copyOf(ids);
   }

   ApprovedExpectation approved(CanonicalCase testCase) {
      List<String> texts = new ArrayList<>();
      texts.addAll(testCase.metadataStrings("assertionPlan"));
      texts.add(testCase.expectedResult());
      texts.add(testCase.steps());
      String joined = String.join("\n", texts);

      String method = "";
      String path = "";
      Matcher methodPath = METHOD_PATH.matcher(joined);
      if (methodPath.find()) {
         method = methodPath.group(1).toLowerCase(Locale.ROOT);
         path = methodPath.group(2);
      }
      String requestBody = "";
      Matcher request = APPROVED_REQUEST_BODY.matcher(joined);
      if (request.find()) {
         requestBody = normalize(request.group(1));
      }

      Set<Integer> statuses = numbers(APPROVED_STATUS, joined);
      Set<Integer> businessCodes = numbers(APPROVED_BUSINESS_CODE, joined);
      Set<String> bodyFields = fields(APPROVED_BODY_FIELD, joined);
      for (String text : texts) {
         Matcher responseField = RESPONSE_FIELD.matcher(text);
         while (responseField.find()) {
            String field = responseField.group(1);
            if (!NON_BODY_FIELDS.contains(field.toLowerCase(Locale.ROOT))) {
               bodyFields.add(field);
            }
         }
      }
      List<String> criteria = new ArrayList<>();
      for (String criterion : testCase.metadataStrings("requirementCriteria")) {
         if (isRequirementCriterion(criterion)) {
            criteria.add(criterion);
         }
      }
      return new ApprovedExpectation(method, path, requestBody, immutable(statuses),
         immutable(businessCodes), immutable(bodyFields), List.copyOf(criteria));
   }

   SourceFacts facts(FeatureSource source) {
      Objects.requireNonNull(source, "source");
      String text = source.text() != null ? source.text()
         : new String(source.bytes(), StandardCharsets.UTF_8);
      Set<Integer> statuses = numbers(FACT_STATUS, text);
      Set<Integer> businessCodes = numbers(FACT_BUSINESS_CODE, text);
      Set<String> bodyFields = new LinkedHashSet<>();
      Matcher responseField = RESPONSE_FIELD.matcher(text);
      while (responseField.find()) {
         String field = responseField.group(1);
         if (!NON_BODY_FIELDS.contains(field.toLowerCase(Locale.ROOT))) {
            bodyFields.add(field);
         }
      }

      List<String> scenarioIds = new ArrayList<>();
      List<String> assertionIds = new ArrayList<>();
      Set<String> leafCriteria = new LinkedHashSet<>();
      Set<String> bareCriteria = new LinkedHashSet<>();
      for (String line : text.split("\\R")) {
         String trimmed = line.trim();
         if (!trimmed.startsWith("@")) {
            continue;
         }
         for (String token : trimmed.split("\\s+")) {
            String value = tagValue(token, "@scenario=");
            if (value == null) {
               value = tagValue(token, "@id=");
            }
            if (value != null && isStableId(value)
               && !scenarioIds.contains(value)) {
               scenarioIds.add(value);
            }
            String assertion = tagValue(token, "@assertion=");
            if (assertion != null && isStableId(assertion)
               && !assertionIds.contains(assertion)) {
               assertionIds.add(assertion);
            }
            String criterion = tagValue(token, "@req=");
            if (criterion == null) {
               criterion = tagValue(token, "@criterion=");
            }
            if (criterion != null) {
               if (isBareRequirementParent(criterion)) {
                  bareCriteria.add(criterion);
               } else if (isRequirementCriterion(criterion)) {
                  leafCriteria.add(criterion);
               }
            }
         }
      }

      String method = "";
      Matcher methodMatcher = FACT_METHOD.matcher(text);
      if (methodMatcher.find()) {
         method = methodMatcher.group(1).toLowerCase(Locale.ROOT);
      }
      String path = "";
      Matcher pathMatcher = FACT_PATH.matcher(text);
      if (pathMatcher.find()) {
         path = pathMatcher.group(1);
      }
      String requestBody = "";
      Matcher requestMatcher = FACT_REQUEST.matcher(text);
      if (requestMatcher.find()) {
         requestBody = normalize(balancedJson(text, requestMatcher.start(1)));
      }

      boolean scenarioPresent = text.contains("Scenario:");
      boolean featurePresent = text.contains("Feature:");
      return new SourceFacts(text, featurePresent, scenarioPresent, source.editable(), method,
         path, requestBody, immutable(statuses), immutable(businessCodes),
         immutable(bodyFields), immutable(leafCriteria), immutable(bareCriteria),
         List.copyOf(scenarioIds), List.copyOf(assertionIds), !businessCodes.isEmpty(),
         !bodyFields.isEmpty());
   }

   List<String> unapproved(ApprovedExpectation approved, SourceFacts facts) {
      List<String> unapproved = new ArrayList<>();
      for (Integer status : facts.statuses()) {
         if (!approved.statuses().contains(status)) {
            unapproved.add("status:" + status);
         }
      }
      for (Integer code : facts.businessCodes()) {
         if (!approved.businessCodes().contains(code)) {
            unapproved.add("businessCode:" + code);
         }
      }
      for (String field : facts.bodyFields()) {
         if (!approved.bodyFields().contains(field)) {
            unapproved.add("body:" + field);
         }
      }
      if (!approved.method().isBlank() && !facts.method().isBlank()
         && !approved.method().equalsIgnoreCase(facts.method())) {
         unapproved.add("method:" + facts.method().toUpperCase(Locale.ROOT));
      }
      if (!approved.path().isBlank() && !facts.path().isBlank()
         && !approved.path().equals(facts.path())) {
         unapproved.add("path:" + facts.path());
      }
      if (!approved.requestBody().isBlank() && !facts.requestBody().isBlank()
         && !approved.requestBody().equals(facts.requestBody())) {
         unapproved.add("request:" + facts.requestBody());
      }
      return List.copyOf(unapproved);
   }

   /**
    * Deterministic approved source. It contains only the approved expectation; no imported asset
    * or model prose contributes an assertion.
    */
   String renderFeature(CanonicalCase testCase) {
      ApprovedExpectation approved = approved(testCase);
      if (approved.method().isBlank() || approved.path().isBlank()) {
         throw new IllegalArgumentException(
            "the approved case has no approved REST method/path evidence: " + testCase.caseId());
      }
      if (approved.statuses().isEmpty()) {
         throw new IllegalArgumentException(
            "the approved case has no approved status expectation: " + testCase.caseId());
      }
      if (approved.criteria().isEmpty()) {
         throw new IllegalArgumentException(
            "the approved case has no leaf requirement criterion: " + testCase.caseId());
      }
      String scenarioId = stableId(testCase.caseId() + "-main");
      StringBuilder text = new StringBuilder();
      text.append("Feature: ").append(testCase.caseId()).append(' ')
         .append(testCase.title()).append("\n\n");
      text.append("  @scenario=").append(scenarioId).append('\n');
      text.append("  ");
      boolean first = true;
      for (String criterion : approved.criteria()) {
         if (!first) {
            text.append(' ');
         }
         first = false;
         text.append("@req=").append(criterion);
      }
      text.append('\n');
      text.append("  ");
      int assertion = 0;
      for (int index = 0; index < approved.statuses().size(); index++) {
         text.append(index == 0 ? "" : " ")
            .append("@assertion=").append(testCase.caseId()).append("-A").append(++assertion);
      }
      for (int index = 0; index < approved.businessCodes().size(); index++) {
         text.append(" @assertion=").append(testCase.caseId()).append("-A").append(++assertion);
      }
      for (int index = 0; index < approved.bodyFields().size(); index++) {
         text.append(" @assertion=").append(testCase.caseId()).append("-A").append(++assertion);
      }
      if (assertion == 0) {
         text.append("@assertion=").append(testCase.caseId()).append("-A1");
      }
      text.append('\n');
      text.append("  Scenario: approved ").append(testCase.caseId()).append(" REST contract\n");
      text.append("    * method ").append(approved.method()).append('\n');
      text.append("    * url '").append(approved.path()).append("'\n");
      if (!approved.requestBody().isBlank()) {
         text.append("    * request ").append(approved.requestBody()).append('\n');
      }
      for (Integer status : approved.statuses()) {
         text.append("    * status ").append(status).append('\n');
      }
      for (Integer code : approved.businessCodes()) {
         text.append("    * match response.code == ").append(code).append('\n');
      }
      for (String field : approved.bodyFields()) {
         text.append("    * match response.").append(field).append(" == '#notnull'\n");
      }
      return text.toString();
   }

   private static <T> Set<T> immutable(Set<T> values) {
      return Collections.unmodifiableSet(new LinkedHashSet<>(values));
   }

   private static Set<Integer> numbers(Pattern pattern, String text) {
      Set<Integer> values = new TreeSet<>();
      Matcher matcher = pattern.matcher(text);
      while (matcher.find()) {
         values.add(Integer.parseInt(matcher.group(1)));
      }
      return new LinkedHashSet<>(values);
   }

   private static Set<String> fields(Pattern pattern, String text) {
      Set<String> values = new LinkedHashSet<>();
      Matcher matcher = pattern.matcher(text);
      while (matcher.find()) {
         values.add(matcher.group(1));
      }
      return values;
   }

   private static String tagValue(String token, String prefix) {
      if (!token.startsWith(prefix)) {
         return null;
      }
      String value = token.substring(prefix.length());
      return value.isBlank() ? null : value;
   }

   private static String balancedJson(String text, int start) {
      int depth = 0;
      for (int index = start; index < text.length(); index++) {
         char current = text.charAt(index);
         if (current == '{') {
            depth++;
         } else if (current == '}') {
            depth--;
            if (depth == 0) {
               return text.substring(start, index + 1);
            }
         }
      }
      return "";
   }

   private static String normalize(String value) {
      return value == null ? "" : value.replaceAll("\\s+", "");
   }

   private static boolean isStableId(String value) {
      return value != null && STABLE_ID.matcher(value).matches();
   }

   private static boolean isBareRequirementParent(String value) {
      return value != null && REQUIREMENT_PARENT.matcher(value).matches();
   }

   private static boolean isRequirementCriterion(String value) {
      return value != null && REQUIREMENT_CRITERION.matcher(value).matches();
   }

   private static String stableId(String value) {
      String candidate = value.replaceAll("[^A-Za-z0-9._:-]", "-");
      if (candidate.isEmpty() || !Character.isLetterOrDigit(candidate.charAt(0))) {
         candidate = "case-" + candidate;
      }
      if (candidate.length() > 128) {
         candidate = candidate.substring(0, 128);
      }
      return candidate;
   }
}
