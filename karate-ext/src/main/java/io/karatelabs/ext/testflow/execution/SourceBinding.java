package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.gherkin.Feature;
import io.karatelabs.gherkin.FeatureSection;
import io.karatelabs.gherkin.Scenario;
import io.karatelabs.gherkin.Tag;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Exact source binding for the current phase's supported shapes: a REST {@code .feature} or a
 * desktop Web {@code .js} check.
 *
 * <p>This is the single source of truth for the canonical {@code .js} header parse and for the
 * exact scenario/assertion/leaf-criterion mapping checks. Unknown extensions and channel/source
 * mismatches fail closed; the shared parser prevents gateway selection and static/validation
 * mapping from drifting.</p>
 */
final class SourceBinding {

   enum Shape {
      REST_FEATURE,
      WEB_JS
   }

   static final class Binding {

      private final Shape shape;
      private final List<String> issues;

      Binding(Shape shape, List<String> issues) {
         this.shape = shape;
         this.issues = List.copyOf(issues);
      }

      Shape shape() {
         return shape;
      }

      List<String> issues() {
         return issues;
      }
   }

   record JsHeader(String scenarioId, List<String> assertionIds, List<String> criteria) {
      JsHeader {
         scenarioId = scenarioId == null ? "" : scenarioId;
         assertionIds = List.copyOf(assertionIds);
         criteria = List.copyOf(criteria);
      }
   }

   private static final Pattern REQUIREMENT_PARENT =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
   private static final Pattern REQUIREMENT_CRITERION =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*/[A-Za-z0-9][A-Za-z0-9._:-]*");
   private static final Pattern HEADER_ANNOTATION =
      Pattern.compile("^//\\s*@(\\w+):\\s*(.+)$");

   private SourceBinding() {
   }

   static Binding check(Workspace workspace, CanonicalCase approvedCase,
                        AutomationManifest manifest) {
      Objects.requireNonNull(approvedCase, "approvedCase");
      Objects.requireNonNull(manifest, "manifest");
      List<String> issues = new ArrayList<>();
      if (workspace == null) {
         add(issues, "context.required");
         return new Binding(null, issues);
      }
      if (!approvedCase.caseId().equals(manifest.caseId())) {
         add(issues, "approvedCase.id");
      }
      if (!AutomationManifest.caseDigest(approvedCase).equals(manifest.approvedCaseDigest())) {
         add(issues, "approvedCase.digest");
      }
      Shape shape = shape(manifest.scriptRef());
      if (shape == null) {
         add(issues, "source.shape");
         return new Binding(null, issues);
      }
      if (shape == Shape.REST_FEATURE && !restChannel(approvedCase)) {
         add(issues, "channel.mismatch");
      }
      if (shape == Shape.WEB_JS && !webChannel(approvedCase)) {
         add(issues, "channel.mismatch");
      }
      Path source;
      byte[] bytes;
      try {
         source = workspace.resolve(manifest.scriptRef());
         if (!Files.isRegularFile(source)) {
            add(issues, "source.missing");
            return new Binding(shape, issues);
         }
         bytes = Files.readAllBytes(source);
      } catch (IOException | RuntimeException e) {
         add(issues, "source.missing");
         return new Binding(shape, issues);
      }
      if (manifest.sourceDigest().isBlank()
         || !Sha256.a(bytes).equals(manifest.sourceDigest())) {
         add(issues, "source.digest");
      }
      if (!issues.isEmpty()) {
         return new Binding(shape, issues);
      }
      SourceTags tags;
      try {
         tags = shape == Shape.WEB_JS ? jsTags(bytes) : featureTags(bytes);
      } catch (RuntimeException e) {
         add(issues, "source.parse");
         return new Binding(shape, issues);
      }

      Set<String> scenarioIds = new LinkedHashSet<>();
      for (ScenarioTags scenario : tags.scenarios()) {
         if (scenario.scenarioId().isBlank()) {
            add(issues, "scenario.blank");
         } else if (!scenarioIds.add(scenario.scenarioId())) {
            add(issues, "scenario.duplicate");
         }
      }
      if (!scenarioIds.equals(new LinkedHashSet<>(manifest.scenarioStableIds()))) {
         add(issues, "scenario.mapping");
      }
      if (!tags.assertionIds().equals(new LinkedHashSet<>(manifest.assertionIds()))) {
         add(issues, "assertion.mapping");
      }
      if (!tags.criteria().equals(new LinkedHashSet<>(manifest.requirementCriteria()))) {
         add(issues, "requirementCriterion.mapping");
      }
      for (String criterion : tags.criteria()) {
         if (REQUIREMENT_PARENT.matcher(criterion).matches()) {
            add(issues, "requirementCriteria.bareParent");
         } else if (!REQUIREMENT_CRITERION.matcher(criterion).matches()) {
            add(issues, "requirementCriterion.mapping");
         }
      }
      for (ScenarioTags scenario : tags.scenarios()) {
         int criteria = scenario.criteria().size();
         int assertions = scenario.assertionIds().size();
         if (criteria == 0 || assertions == 0
            || (criteria != 1 && criteria != assertions)) {
            add(issues, "requirementCriterion.notCovered");
            break;
         }
      }
      if (!manifest.requirementCriteria().isEmpty()
         && manifest.requirementCriteria().size() != 1
         && manifest.requirementCriteria().size() != manifest.assertionIds().size()) {
         add(issues, "requirementCriterion.notCovered");
      }
      return new Binding(shape, issues);
   }

   static Shape shape(String scriptRef) {
      String path = scriptRef == null ? "" : scriptRef;
      if (path.endsWith(".feature")) {
         return Shape.REST_FEATURE;
      }
      if (path.endsWith(".js")) {
         return Shape.WEB_JS;
      }
      return null;
   }

   static boolean restChannel(CanonicalCase testCase) {
      String protocol = testCase.metadataText("protocol").toLowerCase(Locale.ROOT);
      String surface = testCase.metadataText("surface").toLowerCase(Locale.ROOT);
      return Set.of("rest", "http", "https").contains(protocol) && "api".equals(surface);
   }

   static boolean webChannel(CanonicalCase testCase) {
      String protocol = testCase.metadataText("protocol").toLowerCase(Locale.ROOT);
      String surface = testCase.metadataText("surface").toLowerCase(Locale.ROOT);
      return Set.of("web", "http", "https").contains(protocol) && "web".equals(surface);
   }

   /** Canonical {@code // @scenario:}/{@code @assertion:}/{@code @req:} header parse. */
   static JsHeader jsHeader(byte[] bytes) {
      String scenario = "";
      List<String> assertions = new ArrayList<>();
      List<String> criteria = new ArrayList<>();
      for (String raw : new String(bytes, StandardCharsets.UTF_8).split("\\R")) {
         String line = raw.trim();
         if (!line.startsWith("//")) {
            if (line.isEmpty()) {
               continue;
            }
            break;
         }
         Matcher annotation = HEADER_ANNOTATION.matcher(line);
         if (!annotation.matches()) {
            continue;
         }
         String key = annotation.group(1).toLowerCase(Locale.ROOT);
         String value = annotation.group(2).trim();
         switch (key) {
            case "scenario" -> {
               if (!scenario.isEmpty() && !scenario.equals(value)) {
                  throw new IllegalArgumentException(
                     "the check carries multiple scenario ids");
               }
               scenario = value;
            }
            case "assertion" -> {
               for (String item : value.split(",")) {
                  addUnique(assertions, item);
               }
            }
            case "req" -> {
               for (String item : value.split(",")) {
                  addUnique(criteria, item);
               }
            }
            default -> {
            }
         }
      }
      return new JsHeader(scenario, assertions, criteria);
   }

   private static SourceTags jsTags(byte[] bytes) {
      JsHeader header = jsHeader(bytes);
      List<ScenarioTags> scenarios = List.of(new ScenarioTags(header.scenarioId(),
         header.assertionIds(), header.criteria()));
      return new SourceTags(scenarios);
   }

   private static SourceTags featureTags(byte[] bytes) {
      FeatureSource featureSource = FeatureSource.of(bytes);
      Feature feature = featureSource.feature();
      if (feature == null || !featureSource.editable()) {
         throw new IllegalArgumentException("the saved source is not a parseable feature");
      }
      List<ScenarioTags> scenarios = new ArrayList<>();
      for (FeatureSection section : feature.getSections()) {
         Scenario scenario = section.getScenario();
         if (scenario == null) {
            continue;
         }
         String scenarioId = "";
         List<String> assertionIds = new ArrayList<>();
         List<String> criteria = new ArrayList<>();
         List<Tag> tags = scenario.getTags() == null ? List.of() : scenario.getTags();
         for (Tag tag : tags) {
            String text = tag.getText();
            if (text.startsWith("scenario=")) {
               String value = text.substring("scenario=".length());
               if (scenarioId.isEmpty()) {
                  scenarioId = value;
               } else if (!scenarioId.equals(value)) {
                  throw new IllegalArgumentException("a scenario carries multiple ids");
               }
            } else if (text.startsWith("assertion=")) {
               addUnique(assertionIds, text.substring("assertion=".length()));
            } else if (text.startsWith("req=")) {
               addUnique(criteria, text.substring("req=".length()));
            }
         }
         scenarios.add(new ScenarioTags(scenarioId, assertionIds, criteria));
      }
      return new SourceTags(scenarios);
   }

   private static void addUnique(List<String> values, String value) {
      String text = value == null ? "" : value.trim();
      if (!text.isEmpty() && !values.contains(text)) {
         values.add(text);
      }
   }

   private static void add(List<String> issues, String issue) {
      if (issue != null && !issue.isBlank() && !issues.contains(issue)) {
         issues.add(issue);
      }
   }

   private record ScenarioTags(String scenarioId, List<String> assertionIds,
                               List<String> criteria) {
      ScenarioTags {
         scenarioId = scenarioId == null ? "" : scenarioId;
         assertionIds = List.copyOf(assertionIds);
         criteria = List.copyOf(criteria);
      }
   }

   private record SourceTags(List<ScenarioTags> scenarios) {

      Set<String> assertionIds() {
         Set<String> ids = new LinkedHashSet<>();
         for (ScenarioTags scenario : scenarios) {
            ids.addAll(scenario.assertionIds());
         }
         return ids;
      }

      Set<String> criteria() {
         Set<String> values = new LinkedHashSet<>();
         for (ScenarioTags scenario : scenarios) {
            values.addAll(scenario.criteria());
         }
         return values;
      }
   }
}
