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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Exact source binding for REST {@code .feature}, desktop Web {@code .js}, and deterministic
 * conditional protocol {@code .feature} preparation. Conditional sources must byte-match the
 * approved protocol plan; source binding does not supply a missing real-provider observation adapter.
 *
 * <p>This is the single source of truth for the canonical {@code .js} header parse and for the
 * exact scenario/assertion/leaf-criterion mapping checks. Supported eligibility is deliberately
 * limited to a formal, explicitly candidate-yes REST {@code .feature} ({@code automation.layer=api})
 * or desktop Web {@code .js} ({@code automation.layer=ui}); functional case types may use either
 * automation method, performance/native/unknown layers or channels are excluded, and unknown
 * extensions or channel/source mismatches fail closed. Scenario outlines and duplicate source ids
 * are rejected rather than guessed. The shared parser prevents gateway selection and
 * static/validation mapping from drifting.</p>
 */
final class SourceBinding {

   enum Shape {
      REST_FEATURE,
      PROTOCOL_FEATURE,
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
   private static final Set<String> REST_PROTOCOLS = Set.of("rest", "http", "https");
   private static final Set<String> WEB_PROTOCOLS = Set.of("web", "http", "https");
   private static final Set<String> KNOWN_LAYERS = Set.of("api", "ui", "performance");
   private static final Set<String> NATIVE = Set.of(
      "mobile", "native", "native-mobile", "appium", "ios", "android");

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
      if (shape == Shape.REST_FEATURE && io.karatelabs.ext.testflow.automation.ProtocolSource.PROTOCOLS
         .contains(approvedCase.metadataText("protocol"))) shape = Shape.PROTOCOL_FEATURE;
      if (shape == null) {
         add(issues, "source.shape");
         return new Binding(null, issues);
      }
      channelPolicy(approvedCase, shape, issues);
      if (!issues.isEmpty()) {
         return new Binding(shape, issues);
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
      if (shape == Shape.PROTOCOL_FEATURE) {
         try {
            if (!java.util.Arrays.equals(bytes, io.karatelabs.ext.testflow.automation.ProtocolSource
               .render(approvedCase).getBytes(StandardCharsets.UTF_8))) add(issues, "protocol.source.review");
         } catch (RuntimeException e) { add(issues, "protocol.source.review"); }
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

   /**
    * Supported channel policy: the design's explicit {@code automation.layer} selects the
    * automation method (REST requires {@code api}, desktop Web requires {@code ui}). The case
    * must be formal with an exact {@code automation.candidate=yes}. Performance and native or
    * unknown layers/channels are always excluded. {@code caseType} is deliberately not required
    * to be {@code api}/{@code ui}: a functional case may use either automation method. Protocol
    * and surface must still agree with the source shape.
    */
   private static void channelPolicy(CanonicalCase approvedCase, Shape shape,
                                     List<String> issues) {
      String layer = automationText(approvedCase, "layer").toLowerCase(Locale.ROOT);
      String candidate = automationText(approvedCase, "candidate");
      String caseType = approvedCase.metadataText("caseType").toLowerCase(Locale.ROOT);
      String protocol = approvedCase.metadataText("protocol").toLowerCase(Locale.ROOT);
      String surface = approvedCase.metadataText("surface").toLowerCase(Locale.ROOT);
      if (!approvedCase.formal()) {
         add(issues, "case.notFormal");
      }
      if (!"yes".equals(candidate)) {
         add(issues, "automation.candidate");
      }
      if ("performance".equals(caseType) || "performance".equals(layer)) {
         add(issues, "performance.blocked");
      }
      String expectedLayer = shape == Shape.WEB_JS ? "ui" : "api";
      if (!expectedLayer.equals(layer)) {
         add(issues, "automation.layer");
      }
      if (shape == Shape.PROTOCOL_FEATURE) {
         if (!io.karatelabs.ext.testflow.automation.ProtocolSource.PROTOCOLS.contains(protocol) || !"api".equals(surface)) {
            add(issues, "channel.mismatch");
         }
      } else if (shape == Shape.REST_FEATURE) {
         if (!REST_PROTOCOLS.contains(protocol) || !"api".equals(surface)) {
            add(issues, "channel.mismatch");
         }
      } else if (!WEB_PROTOCOLS.contains(protocol) || !"web".equals(surface)) {
         add(issues, "channel.mismatch");
      }
      if (NATIVE.contains(layer) || NATIVE.contains(protocol) || NATIVE.contains(surface)
         || NATIVE.contains(caseType)) {
         add(issues, "channel.native");
      }
      if (!KNOWN_LAYERS.contains(layer)) {
         add(issues, "channel.unknown");
      }
   }

   private static String automationText(CanonicalCase testCase, String key) {
      Object value = testCase.metadataMap("automation").get(key);
      return value instanceof String text ? text : "";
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
               if (!scenario.isEmpty()) {
                  throw new IllegalArgumentException(
                     "the check carries duplicate scenario ids");
               }
               scenario = value;
            }
            case "assertion" -> {
               for (String item : value.split(",")) {
                  addStrict(assertions, item, "assertion id");
               }
            }
            case "req" -> {
               for (String item : value.split(",")) {
                  addStrict(criteria, item, "requirement criterion");
               }
            }
            default -> {
            }
         }
      }
      return new JsHeader(scenario, assertions, criteria);
   }

   /**
    * The approved assertion-to-scenario mapping implied by the exact approved source tags. The
    * caller must already have verified the source bytes against the approved source digest; this
    * method only parses those bytes and never consults a run.
    */
   static Map<String, List<String>> scenarioAssertions(byte[] bytes, String scriptRef) {
      Shape shape = shape(scriptRef);
      if (shape == null) {
         return Map.of();
      }
      SourceTags tags = shape == Shape.WEB_JS ? jsTags(bytes) : featureTags(bytes);
      Map<String, List<String>> values = new LinkedHashMap<>();
      for (ScenarioTags scenario : tags.scenarios()) {
         if (scenario.scenarioId().isBlank()) {
            continue;
         }
         List<String> assertions = values.computeIfAbsent(scenario.scenarioId(),
            key -> new ArrayList<>());
         for (String assertion : scenario.assertionIds()) {
            if (!assertions.contains(assertion)) {
               assertions.add(assertion);
            }
         }
      }
      Map<String, List<String>> result = new LinkedHashMap<>();
      values.forEach((key, value) -> result.put(key, List.copyOf(value)));
      return Map.copyOf(result);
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
         if (section.isOutline()) {
            throw new IllegalArgumentException(
               "scenario outlines are not supported by restricted source binding");
         }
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
               } else {
                  throw new IllegalArgumentException("a scenario carries multiple ids");
               }
            } else if (text.startsWith("assertion=")) {
               addStrict(assertionIds, text.substring("assertion=".length()), "assertion id");
            } else if (text.startsWith("req=")) {
               addStrict(criteria, text.substring("req=".length()), "requirement criterion");
            }
         }
         scenarios.add(new ScenarioTags(scenarioId, assertionIds, criteria));
      }
      return new SourceTags(scenarios);
   }

   private static void addStrict(List<String> values, String value, String label) {
      String text = value == null ? "" : value.trim();
      if (text.isEmpty()) {
         return;
      }
      if (values.contains(text)) {
         throw new IllegalArgumentException("duplicate " + label + ": " + text);
      }
      values.add(text);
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
