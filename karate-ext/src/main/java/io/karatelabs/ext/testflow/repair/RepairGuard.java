package io.karatelabs.ext.testflow.repair;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.max.apitest.WeakeningDiff;
import io.karatelabs.ext.testflow.automation.api.ApiAssertionMapper;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.gherkin.FeatureSection;
import io.karatelabs.gherkin.Step;
import io.karatelabs.gherkin.Tag;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Conservative protected-source guard for bounded repair.
 *
 * <p>The guard is a pure diff. It permits setup, navigation, locator, synchronization and
 * environment-reference edits and rejects any change to:</p>
 *
 * <ul>
 *   <li>approved method/path/request-body and status/business-code/body expectation literals;</li>
 *   <li>assertion identity, count or strength (including {@link WeakeningDiff} findings);</li>
 *   <li>{@code @req=} requirement/criterion anchors and scenario/case ids;</li>
 *   <li>the approved execution policy (absolute target hosts/protocols).</li>
 * </ul>
 *
 * <p>REST sources are parsed with the same restricted feature shape as API authoring; desktop Web
 * check sources use their exact comment headers and {@code match.equals(bot.text(...), expected,
 * label)} assertions. Code strings are the stable repair findings; a caller that sees any issue
 * must stop and return to R/T rather than guessing semantics.</p>
 */
public final class RepairGuard {

   private static final Pattern METHOD = Pattern.compile("(?i)^method\\s+(\\S+)\\s*$");
   private static final Pattern PATH = Pattern.compile("(?i)^(?:url|path)\\s+(.+)$");
   private static final Pattern REQUEST = Pattern.compile("(?i)^request\\b(.*)$");
   private static final Pattern STATUS = Pattern.compile(
      "(?i)^status\\s*[:=]?\\s*([1-5]\\d{2})\\s*$");
   private static final Pattern MATCH_STATUS = Pattern.compile(
      "(?i)^match\\s+(?:response[._-]?)?status\\s*==\\s*([1-5]\\d{2})\\s*$");
   private static final Pattern MATCH_BUSINESS = Pattern.compile(
      "(?i)^match\\s+response[._-]?(?:business[._-]?code|biz[._-]?code|code)"
         + "\\s*==\\s*(.+)$");
   private static final Pattern MATCH_BODY = Pattern.compile(
      "(?i)^match\\s+response(?:\\.body)?\\.([A-Za-z_][A-Za-z0-9_]*)\\s*==\\s*(.+)$");

   private static final List<String> ALLOWED_SETUP_PREFIXES = List.of(
      "def ", "configure ", "header ", "cookie ", "param ", "call ", "eval ", "set ",
      "remove ", "retry until ", "waituntil ", "driver ", "robot ", "print ", "assert ");

   private static final Pattern WEB_MATCH_EQUALS = Pattern.compile(
      "^match\\.equals\\(\\s*bot\\.text\\(\\s*\"((?:\\\\.|[^\"\\\\])*)\"\\s*\\)\\s*,"
         + "\\s*\"((?:\\\\.|[^\"\\\\])*)\"\\s*,\\s*\"([^\"]*)\"\\s*\\);?\\s*$");
   private static final Pattern WEB_MATCH_OPERATOR = Pattern.compile("^match\\.([A-Za-z]+)");
   private static final Pattern WEB_GO = Pattern.compile(
      "bot\\.go\\s*\\(\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
   private static final Pattern WEB_PAGE_URL = Pattern.compile(
      "var\\s+pageUrl\\s*=\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
   private static final String WEB_STRING = "\"(?:\\\\.|[^\"\\\\])*\"";
   private static final String WEB_IDENTIFIER = "[A-Za-z_$][A-Za-z0-9_$]*";
   private static final Pattern WEB_VAR_PAGE = Pattern.compile(
      "^var\\s+pageUrl\\s*=\\s*" + WEB_STRING + "\\s*;$");
   private static final Pattern WEB_BOT_GO = Pattern.compile(
      "^bot\\.go\\s*\\(\\s*(?:" + WEB_STRING + "|" + WEB_IDENTIFIER + ")\\s*\\)\\s*;$");
   private static final Pattern WEB_BOT_WAIT = Pattern.compile(
      "^bot\\.wait\\s*\\(\\s*" + WEB_STRING + "\\s*\\)\\s*;$");
   private static final Pattern WEB_BOT_ACT = Pattern.compile(
      "^bot\\.act\\s*\\(\\s*" + WEB_STRING + "\\s*,\\s*" + WEB_STRING
         + "(?:\\s*,\\s*" + WEB_STRING + ")?\\s*\\)\\s*;$");
   private static final Pattern WEB_ROBOT_STEP = Pattern.compile(
      "^Robot\\.step\\s*\\(\\s*" + WEB_STRING + "\\s*,\\s*" + WEB_STRING
         + "\\s*\\)\\s*;$");
   private static final Pattern WEB_SCREENSHOT = Pattern.compile(
      "^bot\\.screenshot\\s*\\(\\s*" + WEB_STRING + "\\s*\\)\\s*;$");
   private static final Pattern HEADER = Pattern.compile(
      "^//\\s*@(scenario|assertion|req|title):\\s*(.*)$");

   public List<ValidationIssue> validate(RepairContext context, byte[] before, byte[] after) {
      List<ValidationIssue> issues = new ArrayList<>();
      if (context == null) {
         add(issues, "context.required", "a protected repair context is required");
         return List.copyOf(issues);
      }
      if (!context.rest() && !context.web()) {
         add(issues, "channel.unsupported",
            "repair supports only the restricted REST and desktop Web channels: "
               + context.channelId());
      }
      if (before == null || after == null) {
         add(issues, "repair.bytes.required", "both before and after source bytes are required");
         return List.copyOf(issues);
      }
      if (!context.sourceDigest().equals(Sha256.a(before))) {
         add(issues, "source.before-digest.changed",
            "the before bytes are not the exact approved source digest");
      }
      if (!context.rest() && !context.web()) {
         return List.copyOf(issues);
      }

      Projection beforeProjection = context.rest()
         ? projectRest(before, "before", issues) : projectWeb(before, "before", issues);
      Projection afterProjection = context.rest()
         ? projectRest(after, "after", issues) : projectWeb(after, "after", issues);
      if (beforeProjection == null || afterProjection == null) {
         return List.copyOf(issues);
      }

      contextProtected(context, afterProjection, issues);
      compareProtected(context, beforeProjection, afterProjection, issues);
      if (context.rest()) {
         weakening(before, after, issues);
      }
      policy(context, afterProjection.urls, issues);
      return List.copyOf(issues);
   }

   private static void contextProtected(RepairContext context, Projection after,
                                        List<ValidationIssue> issues) {
      if (!after.scenarioIds.equals(sorted(context.approvedScenarioIds()))) {
         add(issues, "scenario-id.changed",
            "the repaired source no longer carries the approved scenario ids");
      }
      if (!after.assertionIds.equals(sorted(context.approvedAssertionIds()))) {
         add(issues, "assertion-identity.changed",
            "the repaired source no longer carries the approved assertion ids");
      }
      if (!after.requirementCriteria.equals(sorted(context.approvedRequirementCriteria()))) {
         add(issues, "requirement-anchor.changed",
            "the repaired source no longer carries the approved @req= criterion anchors");
      }
      if (context.web() && !after.caseId.equals(context.caseId())) {
         add(issues, "case-id.changed", "the repaired Web source names a different case id");
      }
   }

   private static void compareProtected(RepairContext context, Projection before,
                                        Projection after, List<ValidationIssue> issues) {
      if (context.web() && !before.caseId.equals(after.caseId)) {
         add(issues, "case-id.changed",
            "a repair may not add, remove or change the Web @title case id");
      }
      if (!before.scenarioIds.equals(after.scenarioIds)) {
         add(issues, "scenario-id.changed", "a repair may not change scenario ids");
      }
      if (!before.assertionIds.equals(after.assertionIds)
         || !before.assertionHeaders.equals(after.assertionHeaders)
         || !before.assertionLabels.equals(after.assertionLabels)) {
         add(issues, "assertion-identity.changed",
            "a repair may not add, remove or rename approved assertion ids");
      }
      if (!before.requirementCriteria.equals(after.requirementCriteria)) {
         add(issues, "requirement-anchor.changed",
            "a repair may not change @req= requirement anchors");
      }
      if (!before.expectedLiterals.equals(after.expectedLiterals)) {
         add(issues, "approved-expectation.changed",
            "a repair may not change approved status/code/body expectation literals");
      }
      if (!before.requestLiterals.equals(after.requestLiterals)) {
         add(issues, "approved-expectation.changed",
            "a repair may not change the approved method, path or request literals");
      }
      if (before.matchCount != after.matchCount
         || !before.matchOperators.equals(after.matchOperators)
         || after.unknownMatch) {
         add(issues, "assertion-strength.changed",
            "a repair may not add, remove, loosen or reshape an assertion");
      }
   }

   private static void weakening(byte[] before, byte[] after, List<ValidationIssue> issues) {
      FeatureSource beforeSource = feature(before);
      FeatureSource afterSource = feature(after);
      if (beforeSource == null || afterSource == null) {
         return;
      }
      for (WeakeningDiff.Flag flag : WeakeningDiff.diff(beforeSource, afterSource)) {
         switch (flag.kind()) {
            case MATCH_LOOSENED, MATCH_DROPPED, STATUS_DROPPED, ADVANCED_STEP_TOUCHED ->
               add(issues, "assertion-strength.changed", flag.message());
            case EXPECTED_DEPENDENCY_CHANGED, REQUEST_INPUT_CHANGED, EXAMPLES_ROW_REMOVED ->
               add(issues, "approved-expectation.changed", flag.message());
            default -> {
            }
         }
      }
   }

   private static void policy(RepairContext context, List<String> urls,
                              List<ValidationIssue> issues) {
      for (String raw : urls) {
         if (raw == null || !raw.contains("://")) {
            continue;
         }
         URI uri;
         try {
            uri = new URI(raw);
         } catch (URISyntaxException e) {
            add(issues, "execution-policy.changed",
               "the repaired source contains a malformed target URL");
            continue;
         }
         String host = uri.getHost();
         if (host != null && !context.executionPolicy().allowedHosts().contains(host)) {
            add(issues, "execution-policy.changed",
               "the repaired source targets a host outside the approved policy: " + host);
         }
         String scheme = uri.getScheme();
         if (scheme != null && !protocolAllowed(context.executionPolicy().protocols(), scheme)) {
            add(issues, "execution-policy.changed",
               "the repaired source uses a protocol outside the approved policy: " + scheme);
         }
      }
   }

   private static boolean protocolAllowed(List<String> protocols, String scheme) {
      if (protocols.isEmpty()) {
         return false;
      }
      String normalized = scheme.toLowerCase(Locale.ROOT);
      if (protocols.contains(normalized)) {
         return true;
      }
      boolean browserish = protocols.contains("rest") || protocols.contains("web");
      return browserish && ("http".equals(normalized) || "https".equals(normalized));
   }

   // ---- REST projection ----

   private static Projection projectRest(byte[] bytes, String side,
                                         List<ValidationIssue> issues) {
      FeatureSource source = feature(bytes);
      if (source == null) {
         add(issues, "source." + side + ".unparseable",
            "the " + side + " REST source is not an editable feature");
         return null;
      }
      Projection projection = new Projection();
      if (source.feature().getBackground() != null
         && source.feature().getBackground().getSteps() != null) {
         for (Step step : source.feature().getBackground().getSteps()) {
            collectRestStep(step, projection);
         }
      }
      for (FeatureSection section : source.feature().getSections()) {
         List<Tag> tags = section.isOutline()
            ? section.getScenarioOutline().getTags() : section.getScenario().getTags();
         for (Tag tag : tags == null ? List.<Tag>of() : tags) {
            collectTag(tag.getText(), projection);
         }
         List<Step> steps = section.isOutline()
            ? section.getScenarioOutline().getSteps() : section.getScenario().getSteps();
         for (Step step : steps == null ? List.<Step>of() : steps) {
            collectRestStep(step, projection);
         }
      }
      projection.normalize();
      return projection;
   }

   private static FeatureSource feature(byte[] bytes) {
      FeatureSource source = FeatureSource.of(bytes);
      return source.editable() ? source : null;
   }

   private static void collectTag(String text, Projection projection) {
      if (text.startsWith("scenario=")) {
         projection.scenarioIds.add(text.substring("scenario=".length()));
      } else if (text.startsWith("assertion=")) {
         projection.assertionIds.add(text.substring("assertion=".length()));
      } else if (text.startsWith("req=")) {
         projection.requirementCriteria.add(text.substring("req=".length()));
      }
   }

   private static void collectRestStep(Step step, Projection projection) {
      String keyword = step.getKeyword() == null ? "" : step.getKeyword();
      String bodyText = step.getText() == null ? "" : step.getText();
      String text = (keyword + " " + bodyText).trim()
         .replaceFirst("(?i)^(Given|When|Then|And|But)\\s+", "")
         .replaceFirst("^\\*\\s*", "").trim();
      text = ApiAssertionMapper.stripTrailingComment(text);
      if (text.isEmpty()) {
         return;
      }
      if (text.toLowerCase(Locale.ROOT).startsWith("match ")) {
         projection.matchCount++;
      }
      Matcher matcher = METHOD.matcher(text);
      if (matcher.matches()) {
         projection.requestLiterals.add("method=" + matcher.group(1).toLowerCase(Locale.ROOT));
         return;
      }
      matcher = PATH.matcher(text);
      if (matcher.matches()) {
         projection.requestLiterals.add("path=" + unquote(matcher.group(1).trim()));
         return;
      }
      matcher = REQUEST.matcher(text);
      if (matcher.matches()) {
         String body = step.getDocString();
         if (body == null || body.isBlank()) {
            body = matcher.group(1).trim();
         }
         projection.requestLiterals.add("request=" + body);
         return;
      }
      matcher = STATUS.matcher(text);
      if (matcher.matches()) {
         projection.expectedLiterals.add("status=" + matcher.group(1));
         projection.matchOperators.add("status");
         return;
      }
      matcher = MATCH_STATUS.matcher(text);
      if (matcher.matches()) {
         projection.expectedLiterals.add("status=" + matcher.group(1));
         projection.matchOperators.add("status");
         return;
      }
      matcher = MATCH_BUSINESS.matcher(text);
      if (matcher.matches()) {
         projection.expectedLiterals.add("business=" + matcher.group(1).trim());
         projection.matchOperators.add("business");
         return;
      }
      matcher = MATCH_BODY.matcher(text);
      if (matcher.matches()) {
         projection.expectedLiterals.add(
            "body." + matcher.group(1) + "==" + matcher.group(2).trim());
         projection.matchOperators.add("body");
         return;
      }
      if (text.toLowerCase(Locale.ROOT).startsWith("match ")) {
         projection.expectedLiterals.add("match=" + text);
         projection.matchOperators.add("match");
         return;
      }
      String lower = text.toLowerCase(Locale.ROOT);
      for (String allowed : ALLOWED_SETUP_PREFIXES) {
         if (lower.startsWith(allowed)) {
            return;
         }
      }
      if (step.getDocString() != null && !step.getDocString().isBlank()) {
         projection.expectedLiterals.add("doc=" + step.getDocString());
      }
      projection.expectedLiterals.add("step=" + text);
   }

   // ---- Web projection ----

   private static Projection projectWeb(byte[] bytes, String side,
                                        List<ValidationIssue> issues) {
      String source;
      try {
         source = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString();
      } catch (CharacterCodingException e) {
         add(issues, "source." + side + ".unparseable",
            "the " + side + " Web source is not valid UTF-8");
         return null;
      }
      Projection projection = new Projection();
      for (String rawLine : source.split("\\R", -1)) {
         String line = rawLine.trim();
         if (line.isEmpty()) {
            continue;
         }
         Matcher header = HEADER.matcher(line);
         if (header.matches()) {
            String kind = header.group(1);
            String value = header.group(2).trim();
            if ("scenario".equals(kind)) {
               addCsv(projection.scenarioIds, value);
            } else if ("assertion".equals(kind)) {
               addCsv(projection.assertionIds, value);
               addCsv(projection.assertionHeaders, value);
            } else if ("req".equals(kind)) {
               addCsv(projection.requirementCriteria, value);
            } else {
               int space = value.indexOf(' ');
               projection.caseId = space < 0 ? value : value.substring(0, space);
            }
            continue;
         }
         if (line.startsWith("var pageUrl")) {
            if (!WEB_VAR_PAGE.matcher(line).matches()) {
               add(issues, "source." + side + ".unparseable",
                  "the " + side + " Web source contains a malformed page URL statement");
               return null;
            }
            Matcher pageUrl = WEB_PAGE_URL.matcher(line);
            if (pageUrl.find()) {
               projection.urls.add(pageUrl.group(1));
            }
            continue;
         }
         if (line.startsWith("bot.go(")) {
            if (!WEB_BOT_GO.matcher(line).matches()) {
               add(issues, "source." + side + ".unparseable",
                  "the " + side + " Web source contains a malformed bot.go statement");
               return null;
            }
            Matcher go = WEB_GO.matcher(line);
            if (go.find()) {
               projection.urls.add(go.group(1));
            }
            continue;
         }
         if (line.startsWith("bot.wait(")) {
            if (!WEB_BOT_WAIT.matcher(line).matches()) {
               add(issues, "source." + side + ".unparseable",
                  "the " + side + " Web source contains a malformed bot.wait statement");
               return null;
            }
            continue;
         }
         if (line.startsWith("bot.act(")) {
            if (!WEB_BOT_ACT.matcher(line).matches()) {
               add(issues, "source." + side + ".unparseable",
                  "the " + side + " Web source contains a malformed bot.act statement");
               return null;
            }
            continue;
         }
         if (line.startsWith("Robot.step(")) {
            if (!WEB_ROBOT_STEP.matcher(line).matches()) {
               add(issues, "source." + side + ".unparseable",
                  "the " + side + " Web source contains a malformed Robot.step statement");
               return null;
            }
            continue;
         }
         if (line.startsWith("bot.screenshot(")) {
            if (!WEB_SCREENSHOT.matcher(line).matches()) {
               add(issues, "source." + side + ".unparseable",
                  "the " + side + " Web source contains a malformed bot.screenshot statement");
               return null;
            }
            continue;
         }
         if (!line.startsWith("match.")) {
            if (line.startsWith("//")) {
               continue;
            }
            add(issues, "source." + side + ".unparseable",
               "the " + side + " Web source contains an unrecognized statement");
            return null;
         }
         projection.matchCount++;
         Matcher equals = WEB_MATCH_EQUALS.matcher(line);
         if (equals.matches()) {
            projection.expectedLiterals.add(equals.group(2));
            projection.matchOperators.add("equals");
            String label = equals.group(3).trim();
            int space = label.indexOf(' ');
            String assertionId = space < 0 ? label : label.substring(0, space);
            if (!assertionId.isBlank()) {
               projection.assertionIds.add(assertionId);
               projection.assertionLabels.add(assertionId);
            }
         } else {
            projection.unknownMatch = true;
            Matcher operator = WEB_MATCH_OPERATOR.matcher(line);
            projection.matchOperators.add(operator.find() ? operator.group(1) : "unknown");
         }
      }
      if (projection.scenarioIds.isEmpty() && projection.assertionIds.isEmpty()
         && projection.requirementCriteria.isEmpty()) {
         add(issues, "source." + side + ".unparseable",
            "the " + side + " Web source has no approved sc/id/@req headers");
         return null;
      }
      projection.normalize();
      return projection;
   }

   // ---- helpers ----

   private static void addCsv(List<String> target, String value) {
      for (String part : value.split(",")) {
         String trimmed = part.trim();
         if (!trimmed.isEmpty()) {
            target.add(trimmed);
         }
      }
   }

   private static String unquote(String raw) {
      String value = raw.trim();
      if (value.length() >= 2 && (value.charAt(0) == '\'' || value.charAt(0) == '"')
         && value.charAt(value.length() - 1) == value.charAt(0)) {
         return value.substring(1, value.length() - 1);
      }
      return value;
   }

   private static List<String> sorted(List<String> values) {
      return values.stream().distinct().sorted().toList();
   }

   private static void add(List<ValidationIssue> issues, String code, String message) {
      for (ValidationIssue issue : issues) {
         if (issue.code().equals(code)) {
            return;
         }
      }
      issues.add(ValidationIssue.of(code, message));
   }

   private static final class Projection {

      String caseId = "";
      final List<String> scenarioIds = new ArrayList<>();
      final List<String> assertionIds = new ArrayList<>();
      final List<String> assertionHeaders = new ArrayList<>();
      final List<String> assertionLabels = new ArrayList<>();
      final List<String> requirementCriteria = new ArrayList<>();
      final List<String> expectedLiterals = new ArrayList<>();
      final List<String> requestLiterals = new ArrayList<>();
      final List<String> matchOperators = new ArrayList<>();
      final List<String> urls = new ArrayList<>();
      int matchCount;
      boolean unknownMatch;

      void normalize() {
         replace(scenarioIds, sorted(scenarioIds));
         replace(assertionIds, sorted(assertionIds));
         replace(assertionHeaders, sorted(assertionHeaders));
         replace(assertionLabels, sorted(assertionLabels));
         replace(requirementCriteria, sorted(requirementCriteria));
         replace(expectedLiterals, sorted(expectedLiterals));
         replace(requestLiterals, sorted(requestLiterals));
      }

      private static void replace(List<String> target, List<String> values) {
         target.clear();
         target.addAll(values);
      }
   }
}
