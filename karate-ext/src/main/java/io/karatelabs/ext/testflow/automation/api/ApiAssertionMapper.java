package io.karatelabs.ext.testflow.automation.api;

import io.karatelabs.common.Json;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AssertionMapping;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.gherkin.Feature;
import io.karatelabs.gherkin.FeatureSection;
import io.karatelabs.gherkin.Scenario;
import io.karatelabs.gherkin.Step;
import io.karatelabs.gherkin.Tag;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic bridge from the approved canonical case to parsed source evidence and stable
 * mappings.
 *
 * <p>The approved case is the only source of business expectations, and they are parsed once into
 * explicit oracles (method, path, request JSON, statuses, business codes and body field values).
 * Candidate evidence comes only from parsed Karate scenarios and steps: comments, print/no-op
 * steps and tags outside the owning scenario can never satisfy a requirement. Ambiguous,
 * negated, nested or unparseable approved prose is rejected for explicit clarification instead of
 * being weakened to presence checks.</p>
 */
public final class ApiAssertionMapper {

   private static final Pattern EXACT_METHOD_PATH = Pattern.compile(
      "(?i)^(GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS)\\s+(\\S+)$");
   private static final Pattern EXACT_REQUEST_BODY = Pattern.compile(
      "(?is)^(?:request\\s+body|请求体)\\s*[:=]?\\s*([\\{\\[].*)$");
   private static final Pattern EXACT_STATUS = Pattern.compile(
      "(?i)^(?:status|状态码|响应状态|响应状态码|response\\.status|http status)"
         + "\\s*[:=]?\\s*([1-5]\\d{2})$");
   private static final Pattern EXACT_BUSINESS = Pattern.compile(
      "(?i)^(?:business[._-]?code|biz[._-]?code|业务码|业务代码|返回码|响应码|"
         + "response\\.code)\\s*[:=]?\\s*(-?\\d+)$");
   private static final Pattern BODY_PREFIX = Pattern.compile(
      "(?i)^(?:body|response|响应体)[\\s.:]*([A-Za-z_][A-Za-z0-9_.]*)"
         + "\\s*(.*)$");
   /** One restricted positive equality-operator set, used by first and subsequent clauses. */
   private static final List<String> EQUALITY_OPERATORS = List.of("==", "=", "等于", "为", "是");
   private static final Pattern BODY_SUBSEQUENT_FIELD =
      Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)(.*)$");
   /**
    * The complete positive unquoted-literal grammar: numeric/boolean/null scalars or exactly one
    * ASCII-safe token. Any whitespace, non-ASCII text, quotes, connector or operator requires a
    * properly closed quoted string or valid JSON value.
    */
   private static final Pattern UNQUOTED_TOKEN =
      Pattern.compile("[A-Za-z0-9_./:@${}-]+");
   private static final Pattern STEP_METHOD = Pattern.compile("(?i)^method\\s+(\\S+)\\s*$");
   private static final Pattern STEP_PATH = Pattern.compile("(?i)^(?:url|path)\\s+(.+)$");
   private static final Pattern STEP_REQUEST = Pattern.compile("(?i)^request\\b(.*)$");
   private static final Pattern STEP_STATUS = Pattern.compile(
      "(?i)^status\\s*[:=]?\\s*([1-5]\\d{2})\\s*$");
   private static final Pattern STEP_MATCH_STATUS = Pattern.compile(
      "(?i)^match\\s+(?:response[._-]?)?status\\s*==\\s*([1-5]\\d{2})\\s*$");
   private static final Pattern STEP_MATCH_BUSINESS = Pattern.compile(
      "(?i)^match\\s+response[._-]?(?:business[._-]?code|biz[._-]?code|code)"
         + "\\s*==\\s*(.+)$");
   private static final Pattern STEP_MATCH_BODY = Pattern.compile(
      "(?i)^match\\s+response(?:\\.body)?\\.([A-Za-z_][A-Za-z0-9_]*)"
         + "\\s*==\\s*(.+)$");
   private static final Pattern STEP_OTHER_MATCH = Pattern.compile(
      "(?i)^match\\s+.*\\bresponse\\b.*$");

   private static final Pattern STABLE_ID =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
   private static final Pattern REQUIREMENT_PARENT =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
   private static final Pattern REQUIREMENT_CRITERION =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*/[A-Za-z0-9][A-Za-z0-9._:-]*");
   private static final Pattern ASSERTION_ID =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*-A[0-9]{1,6}");

   /** One explicit approved oracle value. {@code canonical} is JSON-canonical. */
   record Literal(Object value, String canonical) {
   }

   /** All explicitly approved observable oracles for one case. */
   record ApprovedExpectation(String method, String path, String requestBody,
                              Set<Integer> statuses, Set<BigInteger> businessCodes,
                              Map<String, Literal> bodyValues, List<String> criteria) {
   }

   /** Evidence parsed from one owning scenario and its steps. */
   record ScenarioFacts(String stableId, List<String> assertionIds,
                        Set<String> leafCriteria, Set<String> bareCriteria,
                        List<String> methods, List<String> paths, List<String> requestBodies,
                        Set<Integer> statuses, Set<BigInteger> businessCodes,
                        Map<String, Literal> bodyValues, boolean unresolvedPath) {
   }

   /** Full parsed inspection; issues are fail-closed findings, never prose approval. */
   record Inspection(ApprovedExpectation approved, List<ScenarioFacts> scenarios,
                     List<ValidationIssue> issues, boolean featurePresent) {
      boolean has(String code) {
         return issues.stream().anyMatch(issue -> issue.code().equals(code));
      }
   }

   /**
    * Maps the approved case to its first actual stable assertion. Invented candidate observations
    * throw {@link UnapprovedExpectationException}; structural/approved ambiguity throws
    * {@link IllegalArgumentException}.
    */
   public AssertionMapping map(CanonicalCase testCase, FeatureSource source) {
      Objects.requireNonNull(testCase, "testCase");
      Objects.requireNonNull(source, "source");
      Inspection inspection = inspect(testCase, source);
      if (inspection.approved() == null) {
         throw new IllegalArgumentException("the approved case has no explicit observable oracle");
      }
      if (!inspection.featurePresent()) {
         throw new UnapprovedExpectationException(
            "non-feature imported evidence cannot create an approved expectation",
            List.of("feature.required"));
      }
      List<ValidationIssue> unapproved = new ArrayList<>();
      for (ValidationIssue issue : inspection.issues()) {
         if (issue.code().startsWith("expectation.")
            || issue.code().startsWith("request.")
            || issue.code().equals("assertion.mapping.unapproved")) {
            unapproved.add(issue);
         }
      }
      if (!unapproved.isEmpty()) {
         List<String> messages = new ArrayList<>();
         for (ValidationIssue issue : unapproved) {
            messages.add(issue.code() + ": " + issue.message());
         }
         throw new UnapprovedExpectationException(
            "candidate REST source is not the approved oracle: " + String.join("; ", messages),
            messages);
      }
      if (inspection.scenarios().isEmpty()) {
         throw new UnapprovedExpectationException(
            "source with no parsed scenario/assertion evidence cannot create approval",
            List.of("scenario.required"));
      }
      return mappingFor(testCase, inspection.approved(), inspection.scenarios().get(0));
   }

   /** Stable scenario ids that actually occur in the parsed source; never synthesized. */
   List<String> scenarioStableIds(CanonicalCase testCase, FeatureSource source) {
      List<String> ids = new ArrayList<>();
      for (ScenarioFacts facts : inspect(testCase, source).scenarios()) {
         if (facts.stableId() != null && !facts.stableId().isBlank()) {
            ids.add(facts.stableId());
         }
      }
      return List.copyOf(ids);
   }

   /** Stable assertion ids that actually occur in the parsed source; never synthesized. */
   List<String> assertionIds(CanonicalCase testCase, FeatureSource source) {
      List<String> ids = new ArrayList<>();
      for (ScenarioFacts facts : inspect(testCase, source).scenarios()) {
         ids.addAll(facts.assertionIds());
      }
      return List.copyOf(ids);
   }

   /**
    * Strict approved expectation parsing with complete positive clause grammars. Every
    * assertionPlan/expectedResult clause must match a recognized positive form and leave no
    * leftover prose. Negation/ambiguity is rejected by non-recognition, never by scanning
    * captured literal values.
    */
   ApprovedExpectation approved(CanonicalCase testCase) {
      Set<String> methodPaths = new LinkedHashSet<>();
      Set<String> requestBodies = new LinkedHashSet<>();
      Set<Integer> statuses = new TreeSet<>();
      Set<BigInteger> businessCodes = new TreeSet<>();
      Map<String, Literal> bodyValues = new TreeMap<>();

      for (String raw : testCase.metadataStrings("assertionPlan")) {
         parsePlanClause(raw, methodPaths, requestBodies, statuses, businessCodes, bodyValues);
      }
      for (String raw : lines(testCase.steps())) {
         parsePlanClause(raw, methodPaths, requestBodies, statuses, businessCodes, bodyValues);
      }
      for (String raw : lines(testCase.expectedResult())) {
         parseResultClause(raw, methodPaths, statuses, businessCodes, bodyValues);
      }

      if (methodPaths.size() != 1) {
         throw new IllegalArgumentException(
            "approved assertionPlan must pin exactly one positive method/path clause, found "
               + methodPaths);
      }
      String methodPath = methodPaths.iterator().next();
      int space = methodPath.indexOf(' ');
      String method = methodPath.substring(0, space);
      String path = methodPath.substring(space + 1);
      validateApprovedPath(path);
      if (statuses.isEmpty()) {
         throw new IllegalArgumentException("approved case has no explicit status oracle");
      }
      if (businessCodes.isEmpty()) {
         throw new IllegalArgumentException(
            "approved case has no explicit business-code oracle");
      }
      if (bodyValues.isEmpty()) {
         throw new IllegalArgumentException("approved case has no explicit body oracle");
      }
      if (requestBodies.size() > 1) {
         throw new IllegalArgumentException(
            "approved case pins multiple request bodies; explicit clarification is required");
      }

      List<String> criteria = new ArrayList<>();
      for (String criterion : testCase.metadataStrings("requirementCriteria")) {
         if (isBareRequirementParent(criterion)) {
            throw new IllegalArgumentException(
               "approved bare requirement parent cannot anchor a criterion: " + criterion);
         }
         if (!isRequirementCriterion(criterion)) {
            throw new IllegalArgumentException(
               "approved requirement criterion is not a leaf ID/criterion: " + criterion);
         }
         criteria.add(criterion);
      }
      if (criteria.isEmpty()) {
         throw new IllegalArgumentException("approved case has no leaf requirement criterion");
      }
      return new ApprovedExpectation(method, path,
         requestBodies.isEmpty() ? "" : requestBodies.iterator().next(), immutable(statuses),
         immutable(businessCodes), Collections.unmodifiableMap(new TreeMap<>(bodyValues)),
         List.copyOf(criteria));
   }

   private void parsePlanClause(String raw, Set<String> methodPaths,
                                Set<String> requestBodies, Set<Integer> statuses,
                                Set<BigInteger> businessCodes,
                                Map<String, Literal> bodyValues) {
      String line = stripNumbering(raw).trim();
      if (line.isEmpty()) {
         return;
      }
      Matcher methodPath = EXACT_METHOD_PATH.matcher(line);
      if (methodPath.matches()) {
         methodPaths.add(methodPath.group(1).toLowerCase(Locale.ROOT) + " "
            + methodPath.group(2));
         return;
      }
      Matcher requestBody = EXACT_REQUEST_BODY.matcher(line);
      if (requestBody.matches()) {
         requestBodies.add(parseExactJson(line, requestBody.group(1)));
         return;
      }
      Matcher status = EXACT_STATUS.matcher(line);
      if (status.matches()) {
         statuses.add(Integer.parseInt(status.group(1)));
         return;
      }
      Matcher business = EXACT_BUSINESS.matcher(line);
      if (business.matches()) {
         businessCodes.add(bigInteger(business.group(1)));
         return;
      }
      Matcher body = BODY_PREFIX.matcher(line);
      if (body.matches()) {
         parseBodyClauses(body.group(1), body.group(2), bodyValues);
         return;
      }
      if (isRequirementCriterion(line)) {
         return;
      }
      throw new IllegalArgumentException(
         "unrecognized approved assertionPlan clause: " + line);
   }

   private void parseResultClause(String raw, Set<String> methodPaths, Set<Integer> statuses,
                                  Set<BigInteger> businessCodes,
                                  Map<String, Literal> bodyValues) {
      String line = stripNumbering(raw).trim();
      if (line.isEmpty()) {
         return;
      }
      Matcher status = EXACT_STATUS.matcher(line);
      if (status.matches()) {
         statuses.add(Integer.parseInt(status.group(1)));
         return;
      }
      Matcher business = EXACT_BUSINESS.matcher(line);
      if (business.matches()) {
         businessCodes.add(bigInteger(business.group(1)));
         return;
      }
      Matcher body = BODY_PREFIX.matcher(line);
      if (body.matches()) {
         parseBodyClauses(body.group(1), body.group(2), bodyValues);
         return;
      }
      Matcher methodPath = EXACT_METHOD_PATH.matcher(line);
      if (methodPath.matches()) {
         // Recognized evidence, but expectedResult-only action is a documented limitation.
         return;
      }
      throw new IllegalArgumentException(
         "unrecognized approved expectedResult clause: " + line);
   }

   /** Structural body clause parser: connectors split clauses; operators cannot be swallowed. */
   private static void parseBodyClauses(String field, String remainder,
                                        Map<String, Literal> bodyValues) {
      String raw = remainder == null ? "" : remainder.trim();
      if (raw.isEmpty()) {
         throw new IllegalArgumentException(
            "approved body clause has no value for field " + field);
      }
      List<String> clauses = splitBodyClauses(raw);
      for (int index = 0; index < clauses.size(); index++) {
         String clause = clauses.get(index).trim();
         if (clause.isEmpty()) {
            throw new IllegalArgumentException("approved body clause is empty");
         }
         if (index == 0) {
            addBodyValue(field, bodyClauseValue(clause), bodyValues);
            continue;
         }
         Matcher nested = BODY_PREFIX.matcher(clause);
         if (nested.matches()) {
            parseBodyClauses(nested.group(1), nested.group(2), bodyValues);
            continue;
         }
         Matcher subsequent = BODY_SUBSEQUENT_FIELD.matcher(clause);
         if (!subsequent.matches()) {
            throw new IllegalArgumentException(
               "unrecognized approved body sub-clause: " + clause);
         }
         String rest = subsequent.group(2);
         if (rest.isEmpty()) {
            throw new IllegalArgumentException(
               "approved body sub-clause has no value for field " + subsequent.group(1));
         }
         String value;
         if (startsWithEqualityOperator(rest)) {
            value = bodyClauseValue(rest);
         } else if (Character.isWhitespace(rest.charAt(0))) {
            value = bodyClauseValue(rest.trim());
         } else {
            throw new IllegalArgumentException(
               "unrecognized approved body sub-clause: " + clause);
         }
         addBodyValue(subsequent.group(1), value, bodyValues);
      }
   }

   /**
    * Applies the same optional equality-operator rule to the first and every subsequent clause.
    * A leftover or repeated operator is rejected structurally, never folded into the literal.
    */
   private static String bodyClauseValue(String clause) {
      String value = clause.trim();
      if (value.isEmpty()) {
         throw new IllegalArgumentException("approved body clause has no value");
      }
      for (String operator : EQUALITY_OPERATORS) {
         if (value.startsWith(operator)) {
            String remainder = value.substring(operator.length()).trim();
            if (remainder.isEmpty()) {
               throw new IllegalArgumentException(
                  "approved body clause has no value after the equality operator: " + clause);
            }
            if (startsWithEqualityOperator(remainder)) {
               throw new IllegalArgumentException(
                  "approved body clause repeats an equality operator: " + clause);
            }
            return remainder;
         }
      }
      return value;
   }

   private static boolean startsWithEqualityOperator(String value) {
      for (String operator : EQUALITY_OPERATORS) {
         if (value.startsWith(operator)) {
            return true;
         }
      }
      return false;
   }

   /** Splits on explicit connectors outside quotes/JSON so literals are never truncated. */
   private static List<String> splitBodyClauses(String text) {
      List<String> clauses = new ArrayList<>();
      StringBuilder current = new StringBuilder();
      char quote = 0;
      boolean escape = false;
      int depth = 0;
      for (int index = 0; index < text.length(); index++) {
         char value = text.charAt(index);
         if (quote != 0) {
            current.append(value);
            if (escape) {
               escape = false;
            } else if (value == '\\') {
               escape = true;
            } else if (value == quote) {
               quote = 0;
            }
            continue;
         }
         if (value == '\'' || value == '"') {
            quote = value;
            current.append(value);
            continue;
         }
         if (value == '{' || value == '[') {
            depth++;
            current.append(value);
            continue;
         }
         if (value == '}' || value == ']') {
            depth = Math.max(0, depth - 1);
            current.append(value);
            continue;
         }
         if (depth == 0 && (value == ';' || value == '；')) {
            clauses.add(current.toString());
            current.setLength(0);
            continue;
         }
         if (depth == 0 && text.startsWith("并且", index)) {
            clauses.add(current.toString());
            current.setLength(0);
            index++;
            continue;
         }
         if (depth == 0 && value == '且') {
            clauses.add(current.toString());
            current.setLength(0);
            continue;
         }
         current.append(value);
      }
      clauses.add(current.toString());
      return clauses;
   }

   private static void addBodyValue(String field, String rawValue,
                                    Map<String, Literal> bodyValues) {
      if (field.contains(".")) {
         throw new IllegalArgumentException(
            "nested approved body oracle requires explicit clarification: " + field);
      }
      if ("code".equalsIgnoreCase(field) || "status".equalsIgnoreCase(field)) {
         throw new IllegalArgumentException(
            "approved body field conflicts with request/status evidence: " + field);
      }
      Literal value = approvedLiteral(rawValue);
      Literal previous = bodyValues.putIfAbsent(field, value);
      if (previous != null && !previous.canonical().equals(value.canonical())) {
         throw new IllegalArgumentException("conflicting approved body values for " + field);
      }
   }

   private static String parseExactJson(String line, String json) {
      String trimmed = json.trim();
      String balanced = balancedJson(trimmed, 0);
      if (balanced.isEmpty() || !balanced.equals(trimmed)) {
         throw new IllegalArgumentException(
            "approved request-body evidence is not one complete JSON value: " + line);
      }
      try {
         return canonicalJson(Json.parseStrict(trimmed));
      } catch (RuntimeException e) {
         throw new IllegalArgumentException(
            "approved request-body JSON is not parseable: " + line, e);
      }
   }

   /** Parses the real Karate source, never raw text/comments. */
   Inspection inspect(CanonicalCase testCase, FeatureSource source) {
      Objects.requireNonNull(testCase, "testCase");
      Objects.requireNonNull(source, "source");
      List<ValidationIssue> issues = new ArrayList<>();
      ApprovedExpectation approved = null;
      try {
         approved = approved(testCase);
      } catch (RuntimeException e) {
         issues.add(ValidationIssue.of("approved.expectation.unparseable", message(e)));
      }

      Feature feature = source.feature();
      boolean featurePresent = feature != null;
      if (!source.editable()) {
         issues.add(ValidationIssue.of("source.uneditable", source.notEditable()));
      }
      if (feature == null) {
         issues.add(ValidationIssue.of("feature.required",
            "the candidate source has no parsed Feature declaration"));
         return new Inspection(approved, List.of(), List.copyOf(issues), false);
      }
      if (feature.getTags() != null) {
         for (Tag tag : feature.getTags()) {
            issues.add(ValidationIssue.of("feature.tag.unapproved",
               "feature-level tags are not allowed in restricted REST source: " + tag.getText()));
         }
      }
      if (feature.getBackground() != null) {
         issues.add(ValidationIssue.of("background.unsupported",
            "background steps have no owning scenario and cannot carry approved assertions"));
      }

      List<ScenarioFacts> scenarios = new ArrayList<>();
      List<String> scenarioIds = new ArrayList<>();
      Set<String> assertionIdsSeen = new LinkedHashSet<>();
      for (FeatureSection section : feature.getSections()) {
         if (section.isOutline()) {
            issues.add(ValidationIssue.of("scenario.outline.unsupported",
               "scenario outlines are not supported by restricted REST authoring"));
            continue;
         }
         Scenario scenario = section.getScenario();
         if (scenario == null) {
            issues.add(ValidationIssue.of("scenario.parse.error",
               "a feature section has no parseable scenario"));
            continue;
         }
         ScenarioFacts facts;
         try {
            facts = scenarioFacts(scenario, issues);
         } catch (RuntimeException e) {
            issues.add(ValidationIssue.of("source.parse.error",
               "scenario steps could not be parsed safely: " + message(e)));
            continue;
         }
         if (facts.stableId() != null && !facts.stableId().isBlank()) {
            if (scenarioIds.contains(facts.stableId())) {
               issues.add(ValidationIssue.of("scenario.id.duplicate",
                  "scenario stable id occurs more than once: " + facts.stableId()));
            } else {
               scenarioIds.add(facts.stableId());
            }
         }
         for (String assertionId : facts.assertionIds()) {
            if (!assertionIdsSeen.add(assertionId)) {
               issues.add(ValidationIssue.of("assertion.id.duplicate",
                  "assertion id occurs in more than one scenario: " + assertionId));
            }
         }
         scenarios.add(facts);
      }
      if (scenarios.isEmpty()) {
         issues.add(ValidationIssue.of("scenario.required",
            "the candidate source has no scenario"));
      }
      if (approved != null) {
         for (ScenarioFacts facts : scenarios) {
            validateScenario(testCase, approved, facts, issues);
         }
      }
      return new Inspection(approved, List.copyOf(scenarios), List.copyOf(issues),
         featurePresent);
   }

   private ScenarioFacts scenarioFacts(Scenario scenario, List<ValidationIssue> issues) {
      String stableId = "";
      List<String> assertionIds = new ArrayList<>();
      Set<String> leafCriteria = new LinkedHashSet<>();
      Set<String> bareCriteria = new LinkedHashSet<>();
      List<Tag> tags = scenario.getTags() == null ? List.of() : scenario.getTags();
      for (Tag tag : tags) {
         String text = tag.getText();
         if (text.startsWith("scenario=")) {
            String value = text.substring("scenario=".length());
            if (stableId.isEmpty()) {
               stableId = value;
            } else if (!stableId.equals(value)) {
               issues.add(ValidationIssue.of("scenario.id.duplicate",
                  "scenario carries multiple stable ids: " + stableId + " / " + value));
            }
         } else if (text.startsWith("assertion=")) {
            String value = text.substring("assertion=".length());
            if (!isStableId(value)) {
               issues.add(ValidationIssue.of("assertion.id.invalid",
                  "assertion tag is not a stable id: " + value));
            } else if (!assertionIds.contains(value)) {
               assertionIds.add(value);
            } else {
               issues.add(ValidationIssue.of("assertion.id.duplicate",
                  "assertion id occurs more than once: " + value));
            }
         } else if (text.startsWith("req=")) {
            String value = text.substring("req=".length());
            if (isBareRequirementParent(value)) {
               bareCriteria.add(value);
            } else if (isRequirementCriterion(value)) {
               leafCriteria.add(value);
            } else {
               issues.add(ValidationIssue.of("requirement.criterion.anchor.invalid",
                  "requirement anchor is not ID/criterion: " + value));
            }
         } else {
            issues.add(ValidationIssue.of("tag.unapproved",
               "unknown scenario tag in restricted REST source: " + text));
         }
      }

      List<String> methods = new ArrayList<>();
      List<String> paths = new ArrayList<>();
      List<String> requestBodies = new ArrayList<>();
      Set<Integer> statuses = new TreeSet<>();
      Set<BigInteger> businessCodes = new TreeSet<>();
      Map<String, Literal> bodyValues = new TreeMap<>();
      boolean unresolvedPath = false;

      List<Step> steps = scenario.getSteps() == null ? List.of() : scenario.getSteps();
      for (Step step : steps) {
         String keyword = step.getKeyword() == null ? "" : step.getKeyword();
         String bodyText = step.getText() == null ? "" : step.getText();
         String text = (keyword + " " + bodyText).trim()
            .replaceFirst("(?i)^(Given|When|Then|And|But)\\s+", "");
         text = stripTrailingComment(text);
         if (text.isEmpty()) {
            continue;
         }
         if (text.equals("print") || text.startsWith("print ")) {
            issues.add(ValidationIssue.of("step.unsupported",
               "print/logging steps are not allowed in restricted REST source: " + text));
            continue;
         }
         Matcher method = STEP_METHOD.matcher(text);
         if (method.matches()) {
            methods.add(method.group(1).toLowerCase(Locale.ROOT));
            continue;
         }
         Matcher path = STEP_PATH.matcher(text);
         if (path.matches()) {
            String raw = unquote(path.group(1).trim());
            if (raw.isEmpty() || raw.contains("${") || raw.contains("#(") || raw.contains("$(")) {
               unresolvedPath = true;
            }
            paths.add(raw);
            continue;
         }
         Matcher request = STEP_REQUEST.matcher(text);
         if (request.matches()) {
            String body = step.getDocString();
            if (body == null || body.isBlank()) {
               body = request.group(1).trim();
            }
            int start = jsonStart(body, 0);
            if (start < 0) {
               issues.add(ValidationIssue.of("request.body.unparseable",
                  "request step has no parseable JSON body: " + text));
            } else {
               String json = balancedJson(body, start);
               try {
                  requestBodies.add(canonicalJson(Json.parseStrict(json)));
               } catch (RuntimeException e) {
                  issues.add(ValidationIssue.of("request.body.unparseable",
                     "request step JSON is not parseable: " + text));
               }
            }
            continue;
         }
         Matcher status = STEP_STATUS.matcher(text);
         if (!status.matches()) {
            status = STEP_MATCH_STATUS.matcher(text);
         }
         if (status.matches()) {
            statuses.add(Integer.parseInt(status.group(1)));
            continue;
         }
         Matcher code = STEP_MATCH_BUSINESS.matcher(text);
         if (code.matches()) {
            Literal literal = candidateLiteral(code.group(1), false);
            if (literal == null) {
               issues.add(ValidationIssue.of("expectation.businessCode.unparseable",
                  "business-code assertion is not a literal: " + text));
            } else {
               try {
                  businessCodes.add(bigInteger(String.valueOf(literal.value())));
               } catch (IllegalArgumentException e) {
                  issues.add(ValidationIssue.of("expectation.businessCode.unparseable",
                     "business-code assertion is not an integer literal: " + text));
               }
            }
            continue;
         }
         Matcher body = STEP_MATCH_BODY.matcher(text);
         if (body.matches()) {
            String field = body.group(1);
            Literal literal = candidateLiteral(body.group(2), false);
            if (literal == null) {
               issues.add(ValidationIssue.of("expectation.body.unparseable",
                  "body assertion is not an explicit literal: " + text));
            } else {
               Literal previous = bodyValues.putIfAbsent(field, literal);
               if (previous != null && !previous.canonical().equals(literal.canonical())) {
                  issues.add(ValidationIssue.of("expectation.body.unparseable",
                     "body field has conflicting assertions: " + field));
               }
            }
            continue;
         }
         if (STEP_OTHER_MATCH.matcher(text).matches()) {
            issues.add(ValidationIssue.of("assertion.unparseable",
               "response assertion form is not supported: " + text));
         } else {
            issues.add(ValidationIssue.of("step.unsupported",
               "executable step is outside the restricted REST authoring set: " + text));
         }
      }
      return new ScenarioFacts(stableId, List.copyOf(assertionIds), Set.copyOf(leafCriteria),
         Set.copyOf(bareCriteria), List.copyOf(methods), List.copyOf(paths),
         List.copyOf(requestBodies), immutable(statuses), immutable(businessCodes),
         Collections.unmodifiableMap(new TreeMap<>(bodyValues)), unresolvedPath);
   }

   private void validateScenario(CanonicalCase testCase, ApprovedExpectation approved,
                                 ScenarioFacts facts, List<ValidationIssue> issues) {
      if (facts.stableId() == null || facts.stableId().isBlank()) {
         issues.add(ValidationIssue.of("scenario.id.required",
            "every scenario must carry an exact @scenario= source id"));
      } else if (!isStableId(facts.stableId())) {
         issues.add(ValidationIssue.of("scenario.id.invalid",
            "scenario id is not a stable source id: " + facts.stableId()));
      }

      int requiredAssertions = approved.statuses().size()
         + approved.businessCodes().size() + approved.bodyValues().size();
      if (facts.assertionIds().isEmpty()) {
         issues.add(ValidationIssue.of("assertion.id.required",
            "every scenario must carry exact @assertion= source ids"));
      } else if (facts.assertionIds().size() != requiredAssertions) {
         issues.add(ValidationIssue.of("assertion.id.unapproved",
            "assertion ids do not match the approved observable count: expected "
               + requiredAssertions + " got " + facts.assertionIds().size()));
      } else {
         for (String assertionId : facts.assertionIds()) {
            if (!ASSERTION_ID.matcher(assertionId).matches()
               || !assertionId.startsWith(testCase.caseId() + "-A")) {
               issues.add(ValidationIssue.of("assertion.id.unapproved",
                  "assertion id does not occur in this approved scenario mapping: "
                     + assertionId));
            }
         }
      }

      for (String bare : facts.bareCriteria()) {
         issues.add(ValidationIssue.of("requirement.criterion.anchor.required",
            "bare requirement parent '" + bare
               + "' does not anchor an approved acceptance criterion"));
      }
      for (String criterion : approved.criteria()) {
         if (!facts.leafCriteria().contains(criterion)) {
            issues.add(ValidationIssue.of("requirement.criterion.anchor.required",
               "approved criterion has no leaf anchor: " + criterion));
         }
      }
      for (String criterion : facts.leafCriteria()) {
         if (!approved.criteria().contains(criterion)) {
            issues.add(ValidationIssue.of("requirement.criterion.unapproved",
               "source anchors an unapproved criterion: " + criterion));
         }
      }

      if (facts.methods().isEmpty()) {
         issues.add(ValidationIssue.of("request.method.required",
            "the source has no approved method evidence (" + approved.method() + ")"));
      } else if (facts.methods().size() > 1) {
         issues.add(ValidationIssue.of("request.method.extra",
            "the source contains more than one request method: " + facts.methods()));
      } else if (!approved.method().equalsIgnoreCase(facts.methods().get(0))) {
         issues.add(ValidationIssue.of("request.method.mismatch",
            "source method " + facts.methods().get(0) + " differs from approved "
               + approved.method()));
      }

      if (facts.unresolvedPath()) {
         issues.add(ValidationIssue.of("request.path.unresolved",
            "the source target is variable-built or unresolved"));
      } else if (facts.paths().isEmpty()) {
         issues.add(ValidationIssue.of("request.path.required",
            "the source has no approved path evidence (" + approved.path() + ")"));
      } else if (facts.paths().size() > 1) {
         issues.add(ValidationIssue.of("request.path.extra",
            "the source contains more than one request path: " + facts.paths()));
      } else if (!approved.path().equals(facts.paths().get(0))) {
         issues.add(ValidationIssue.of("request.path.mismatch",
            "source path " + facts.paths().get(0) + " differs from approved "
               + approved.path()));
      }

      if (!approved.requestBody().isBlank()) {
         if (facts.requestBodies().isEmpty()) {
            issues.add(ValidationIssue.of("request.body.required",
               "the source has no approved request-body evidence"));
         } else if (facts.requestBodies().size() > 1) {
            issues.add(ValidationIssue.of("request.body.extra",
               "the source contains more than one request body"));
         } else if (!approved.requestBody().equals(facts.requestBodies().get(0))) {
            issues.add(ValidationIssue.of("request.body.mismatch",
               "source request body differs from the approved request evidence"));
         }
      } else if (!facts.requestBodies().isEmpty()) {
         issues.add(ValidationIssue.of("request.body.extra",
            "the source adds a request body that was not approved"));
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

      for (BigInteger code : approved.businessCodes()) {
         if (!facts.businessCodes().contains(code)) {
            issues.add(ValidationIssue.of("expectation.businessCode.required",
               "approved business-code assertion is missing: " + code));
         }
      }
      for (BigInteger code : facts.businessCodes()) {
         if (!approved.businessCodes().contains(code)) {
            issues.add(ValidationIssue.of("expectation.unapproved",
               "source asserts an unapproved business code: " + code));
         }
      }

      for (Map.Entry<String, Literal> entry : approved.bodyValues().entrySet()) {
         Literal actual = facts.bodyValues().get(entry.getKey());
         if (actual == null) {
            issues.add(ValidationIssue.of("expectation.body.required",
               "approved body assertion is missing: " + entry.getKey()));
         } else if (!entry.getValue().canonical().equals(actual.canonical())) {
            issues.add(ValidationIssue.of("expectation.body.mismatch",
               "body field " + entry.getKey() + " does not equal the approved value"));
         }
      }
      for (String field : facts.bodyValues().keySet()) {
         if (!approved.bodyValues().containsKey(field)) {
            issues.add(ValidationIssue.of("expectation.unapproved",
               "source asserts an unapproved body field: " + field));
         }
      }

      if (facts.businessCodes().isEmpty()) {
         issues.add(ValidationIssue.of("assertion.weak",
            "status-only assertions do not verify the approved business code"));
      }
      if (facts.bodyValues().isEmpty()) {
         issues.add(ValidationIssue.of("assertion.weak",
            "status-only assertions do not verify the approved response body"));
      }
   }

   private AssertionMapping mappingFor(CanonicalCase testCase, ApprovedExpectation approved,
                                       ScenarioFacts facts) {
      if (facts.stableId() == null || facts.stableId().isBlank()) {
         throw new IllegalArgumentException("the candidate scenario has no stable source id");
      }
      if (facts.assertionIds().isEmpty()) {
         throw new IllegalArgumentException("the candidate scenario has no stable assertion id");
      }
      String criterion = approved.criteria().get(0);
      for (String candidate : approved.criteria()) {
         if (facts.leafCriteria().contains(candidate)) {
            criterion = candidate;
            break;
         }
      }
      return new AssertionMapping(facts.assertionIds().get(0), facts.stableId(), criterion);
   }

   /**
    * Deterministic approved source. It contains only the approved literal oracles; no imported
    * asset or model prose contributes an assertion.
    */
   String renderFeature(CanonicalCase testCase) {
      ApprovedExpectation approved = approved(testCase);
      String scenarioId = stableId(testCase.caseId() + "-main");
      List<String> assertionIds = new ArrayList<>();
      int count = approved.statuses().size() + approved.businessCodes().size()
         + approved.bodyValues().size();
      for (int index = 1; index <= count; index++) {
         assertionIds.add(stableId(testCase.caseId() + "-A" + index));
      }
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
      for (int index = 0; index < assertionIds.size(); index++) {
         text.append(index == 0 ? "" : " ").append("@assertion=")
            .append(assertionIds.get(index));
      }
      text.append('\n');
      text.append("  Scenario: approved ").append(testCase.caseId())
         .append(" REST contract\n");
      text.append("    * method ").append(approved.method()).append('\n');
      text.append("    * url '").append(approved.path()).append("'\n");
      if (!approved.requestBody().isBlank()) {
         text.append("    * request ").append(approved.requestBody()).append('\n');
      }
      for (Integer status : approved.statuses()) {
         text.append("    * status ").append(status).append('\n');
      }
      for (BigInteger code : approved.businessCodes()) {
         text.append("    * match response.code == ").append(code).append('\n');
      }
      for (Map.Entry<String, Literal> entry : approved.bodyValues().entrySet()) {
         text.append("    * match response.").append(entry.getKey()).append(" == ")
            .append(renderLiteral(entry.getValue())).append('\n');
      }
      return text.toString();
   }

   // ---- parsing helpers ----

   private static String renderLiteral(Literal literal) {
      Object value = literal.value();
      if (value instanceof String text) {
         return "\"" + Json.escape(text) + "\"";
      }
      return literal.canonical();
   }

   /**
    * Applies the restricted literal grammar. Quoted strings and JSON values may contain arbitrary
    * exact text; unquoted values must be one numeric/boolean/null scalar or one ASCII-safe token.
    * Malformed, unbalanced or mismatched quotes are rejected structurally, never accepted as a
    * plain literal.
    */
   private static Literal approvedLiteral(String raw) {
      String value = cleanValue(raw);
      if (value.isEmpty()) {
         throw new IllegalArgumentException("approved body value is empty: " + raw);
      }
      Literal literal;
      if (value.startsWith("'") || value.startsWith("\"")) {
         char quote = value.charAt(0);
         if (!isClosedQuoted(value, quote)) {
            throw new IllegalArgumentException(
               "approved body value has unbalanced or mismatched quotes: " + raw);
         }
         literal = candidateLiteral(value, true);
      } else if (value.startsWith("{") || value.startsWith("[")) {
         literal = candidateLiteral(value, true);
      } else {
         if (value.indexOf('\'') >= 0 || value.indexOf('"') >= 0) {
            throw new IllegalArgumentException(
               "approved body value has unbalanced or mismatched quotes: " + raw);
         }
         if (!UNQUOTED_TOKEN.matcher(value).matches()) {
            throw new IllegalArgumentException(
               "approved body value must be quoted (only numbers, booleans, null or one "
                  + "ASCII-safe token may be unquoted): " + raw);
         }
         literal = candidateLiteral(value, true);
      }
      if (literal == null) {
         throw new IllegalArgumentException(
            "approved body value is not an explicit literal: " + raw);
      }
      return literal;
   }

   /**
    * True only when {@code value} starts with {@code quote} and its one closing quote is the final
    * character. Escaped quotes are ignored.
    */
   private static boolean isClosedQuoted(String value, char quote) {
      boolean escape = false;
      for (int index = 1; index < value.length(); index++) {
         char current = value.charAt(index);
         if (escape) {
            escape = false;
         } else if (current == '\\') {
            escape = true;
         } else if (current == quote) {
            return index == value.length() - 1;
         }
      }
      return false;
   }

   /**
    * Removes a trailing comment outside quotes. {@code #} starts a comment only at the beginning
    * of the text or when preceded by whitespace, so URL fragments ({@code /path#frag}) and
    * {@code #} inside a quoted literal survive unchanged.
    *
    * <p>This is the shared restricted-source grammar: the formal executor reuses it so a statically
    * approved request step with a trailing comment resolves to exactly the same target.</p>
    */
   public static String stripTrailingComment(String raw) {
      if (raw == null || raw.isEmpty()) {
         return "";
      }
      char quote = 0;
      boolean escape = false;
      for (int index = 0; index < raw.length(); index++) {
         char value = raw.charAt(index);
         if (quote != 0) {
            if (escape) {
               escape = false;
            } else if (value == '\\') {
               escape = true;
            } else if (value == quote) {
               quote = 0;
            }
            continue;
         }
         if (value == '\'' || value == '"') {
            quote = value;
            continue;
         }
         if (value == '#'
            && (index == 0 || Character.isWhitespace(raw.charAt(index - 1)))) {
            return raw.substring(0, index).trim();
         }
      }
      return raw.trim();
   }

   /** True only for a parsed response body equality-assertion step; used for mask eligibility. */
   static boolean isResponseBodyAssertionStep(Step step) {
      if (step == null) {
         return false;
      }
      String keyword = step.getKeyword() == null ? "" : step.getKeyword();
      String text = step.getText() == null ? "" : step.getText();
      return STEP_MATCH_BODY.matcher((keyword + " " + text).trim()).matches();
   }

   /**
    * Parses a literal without altering whitespace inside strings. Approved plain words are
    * accepted as strings; candidate plain words are not (they are variables/expressions).
    */
   private static Literal candidateLiteral(String raw, boolean allowPlain) {
      String value = cleanValue(raw);
      if (value.isEmpty() || value.startsWith("#")) {
         return null;
      }
      if ((value.startsWith("'") && value.endsWith("'"))
         || (value.startsWith("\"") && value.endsWith("\""))) {
         String inner = value.substring(1, value.length() - 1);
         if (value.startsWith("'")) {
            inner = inner.replace("\\'", "'").replace("\\\\", "\\");
         } else {
            try {
               inner = String.valueOf(Json.parseStrict(value));
            } catch (RuntimeException e) {
               return null;
            }
         }
         return new Literal(inner, canonicalJson(inner));
      }
      if (value.startsWith("{") || value.startsWith("[")) {
         try {
            return new Literal(Json.parseStrict(value), canonicalJson(Json.parseStrict(value)));
         } catch (RuntimeException e) {
            return null;
         }
      }
      if (value.matches("-?\\d+(\\.\\d+)?")) {
         BigDecimal number = new BigDecimal(value);
         return new Literal(number, canonicalJson(number));
      }
      if ("true".equals(value) || "false".equals(value) || "null".equals(value)) {
         Object parsed = Boolean.parseBoolean(value);
         if ("null".equals(value)) {
            parsed = null;
         }
         return new Literal(parsed, canonicalJson(parsed));
      }
      if (!allowPlain || value.contains("==") || value.contains("!=")) {
         return null;
      }
      return new Literal(value, canonicalJson(value));
   }

   private static String cleanValue(String raw) {
      String value = raw == null ? "" : raw.trim();
      if (value.endsWith("。")) {
         value = value.substring(0, value.length() - 1).trim();
      }
      return value;
   }

   private static void validateApprovedPath(String path) {
      if (path.isBlank() || !(path.startsWith("/") || path.startsWith("http://")
         || path.startsWith("https://"))) {
         throw new IllegalArgumentException(
            "approved path is not a resolvable relative or absolute target: " + path);
      }
      if (path.contains("${") || path.contains("#(") || path.contains("$(")) {
         throw new IllegalArgumentException(
            "approved path is variable-built and requires explicit clarification: " + path);
      }
   }

   private static String cleanPath(String raw) {
      String value = raw == null ? "" : raw.trim();
      while (!value.isEmpty() && "，,;；。)）".indexOf(value.charAt(value.length() - 1)) >= 0) {
         value = value.substring(0, value.length() - 1);
      }
      return value;
   }

   private static String unquote(String value) {
      String trimmed = value.trim();
      if ((trimmed.startsWith("'") && trimmed.endsWith("'"))
         || (trimmed.startsWith("\"") && trimmed.endsWith("\""))) {
         return trimmed.substring(1, trimmed.length() - 1);
      }
      return trimmed;
   }

   private static int jsonStart(String text, int from) {
      for (int index = Math.max(0, from); index < text.length(); index++) {
         char current = text.charAt(index);
         if (current == '{' || current == '[') {
            return index;
         }
         if (!Character.isWhitespace(current) && current != ':' && current != '=') {
            return -1;
         }
      }
      return -1;
   }

   private static String balancedJson(String text, int start) {
      int depth = 0;
      char quote = 0;
      boolean escape = false;
      for (int index = start; index < text.length(); index++) {
         char current = text.charAt(index);
         if (quote != 0) {
            if (escape) {
               escape = false;
            } else if (current == '\\') {
               escape = true;
            } else if (current == quote) {
               quote = 0;
            }
            continue;
         }
         if (current == '\'' || current == '"') {
            quote = current;
         } else if (current == '{' || current == '[') {
            depth++;
         } else if (current == '}' || current == ']') {
            depth--;
            if (depth == 0) {
               return text.substring(start, index + 1);
            }
         }
      }
      return "";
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
      } else if (value instanceof BigDecimal number) {
         out.append(number.stripTrailingZeros().toPlainString());
      } else if (value instanceof Boolean) {
         out.append(value);
      } else if (value instanceof Number) {
         out.append(new BigDecimal(String.valueOf(value)).stripTrailingZeros().toPlainString());
      } else if (value instanceof Map<?, ?> map) {
         Map<String, Object> sorted = new TreeMap<>();
         map.forEach((key, item) -> sorted.put(String.valueOf(key), item));
         out.append('{');
         boolean first = true;
         for (Map.Entry<String, Object> entry : sorted.entrySet()) {
            if (!first) {
               out.append(',');
            }
            first = false;
            out.append('"').append(Json.escape(entry.getKey())).append("\":");
            canonical(entry.getValue(), out);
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

   private static BigInteger bigInteger(String value) {
      try {
         return new BigInteger(value.trim());
      } catch (NumberFormatException e) {
         throw new IllegalArgumentException("business code is not a valid integer: " + value, e);
      }
   }

   private static List<String> lines(String text) {
      if (text == null || text.isBlank()) {
         return List.of();
      }
      return List.of(text.split("\\R"));
   }

   private static String stripNumbering(String line) {
      return line.replaceFirst("^\\s*\\d+[.)、]\\s*", "");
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

   private static <T> Set<T> immutable(Set<T> values) {
      return Collections.unmodifiableSet(new LinkedHashSet<>(values));
   }

   private static String message(Throwable throwable) {
      String message = throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable.getClass().getSimpleName() : message;
   }
}
