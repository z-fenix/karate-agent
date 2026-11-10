package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.AutomationManifestValidator;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.gherkin.Feature;
import io.karatelabs.gherkin.FeatureSection;
import io.karatelabs.gherkin.Scenario;
import io.karatelabs.gherkin.Tag;
import java.io.IOException;
import java.io.UncheckedIOException;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * Complete pre-formal static accounting.
 *
 * <p>For every approved case and every implemented mapping it runs a separate
 * {@code dryRun:true} suite, resolves bare-parent/not-found/not-asserted/NOT-COVERED and
 * zero-selection findings, then revalidates the current authoring evidence through
 * {@link TechnicalValidationService}. All units of a case must be eligible; blocked and
 * unimplemented cases remain in the denominator. Nothing here writes a business execution
 * result or treats a dry run as executed evidence.</p>
 */
public final class StaticEligibilityService {

   private static final String VALIDATION_DIRECTORY = "automation/validation";
   private static final String DRY_RUN_DIRECTORY = VALIDATION_DIRECTORY + "/dry-runs";
   private static final String CHECKLIST = VALIDATION_DIRECTORY + "/static-checklist.json";
   private static final Pattern REQUIREMENT_PARENT =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
   private static final Pattern REQUIREMENT_CRITERION =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*/[A-Za-z0-9][A-Za-z0-9._:-]*");
   private static final Pattern HEADER_ANNOTATION =
      Pattern.compile("^//\\s*@(\\w+):\\s*(.+)$");
   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private final RunGateway gateway;
   private final Workspace workspace;
   private final TechnicalValidationService validator;

   public StaticEligibilityService(RunGateway gateway) {
      this(gateway, null, new TechnicalValidationService());
   }

   public StaticEligibilityService(RunGateway gateway, Workspace workspace) {
      this(gateway, workspace, new TechnicalValidationService());
   }

   public StaticEligibilityService(RunGateway gateway, Workspace workspace,
                                   TechnicalValidationService validator) {
      this.gateway = Objects.requireNonNull(gateway, "gateway");
      this.workspace = workspace;
      this.validator = Objects.requireNonNull(validator, "validator");
   }

   public StaticEligibility account(List<CanonicalCase> approvedCases,
                                    List<AutomationManifest> manifests) {
      Objects.requireNonNull(approvedCases, "approvedCases");
      Objects.requireNonNull(manifests, "manifests");

      Map<String, CanonicalCase> approved = new LinkedHashMap<>();
      for (CanonicalCase testCase : approvedCases) {
         Objects.requireNonNull(testCase, "approvedCases must not contain null cases");
         if (approved.putIfAbsent(testCase.caseId(), testCase) != null) {
            throw new IllegalArgumentException(
               "duplicate approved case id: " + testCase.caseId());
         }
      }
      Map<String, List<AutomationManifest>> byCase = new LinkedHashMap<>();
      for (AutomationManifest manifest : manifests) {
         Objects.requireNonNull(manifest, "manifests must not contain null values");
         byCase.computeIfAbsent(manifest.caseId(), key -> new ArrayList<>()).add(manifest);
      }

      List<StaticEligibility.CaseEligibility> results = new ArrayList<>();
      List<ArtifactRef> artifacts = new ArrayList<>();
      int green = 0;
      int red = 0;
      int blocked = 0;
      int unimplemented = 0;
      for (CanonicalCase testCase : approved.values()) {
         List<AutomationManifest> units =
            byCase.getOrDefault(testCase.caseId(), List.of());
         StaticEligibility.CaseEligibility item = evaluateCase(testCase, units, artifacts);
         results.add(item);
         switch (item.eligibility()) {
            case StaticEligibility.FORMAL_ELIGIBLE_GREEN -> green++;
            case StaticEligibility.FORMAL_ELIGIBLE_PRODUCT_RED -> red++;
            case StaticEligibility.BLOCKED -> blocked++;
            case StaticEligibility.UNIMPLEMENTED -> unimplemented++;
            default -> throw new IllegalStateException(
               "unexpected case eligibility " + item.eligibility());
         }
      }

      StaticEligibility provisional = new StaticEligibility(StaticEligibility.SCHEMA, results,
         approved.size(), green, red, blocked, unimplemented, artifacts);
      if (workspace == null) {
         return provisional;
      }
      ArtifactRef checklist = writeChecklist(provisional);
      List<ArtifactRef> written = new ArrayList<>(provisional.artifacts());
      written.add(checklist);
      return new StaticEligibility(StaticEligibility.SCHEMA, results, approved.size(), green,
         red, blocked, unimplemented, written);
   }

   private StaticEligibility.CaseEligibility evaluateCase(CanonicalCase testCase,
                                                          List<AutomationManifest> units,
                                                          List<ArtifactRef> artifacts) {
      if (units.isEmpty()) {
         return new StaticEligibility.CaseEligibility(testCase.caseId(),
            StaticEligibility.UNIMPLEMENTED, List.of(), List.of("manifest.missing"));
      }
      List<StaticEligibility.UnitEligibility> evaluated = new ArrayList<>();
      List<String> issues = new ArrayList<>();
      boolean anyGreen = false;
      boolean anyRed = false;
      boolean anyBlocked = false;
      boolean anyUnimplemented = false;
      for (int index = 0; index < units.size(); index++) {
         StaticEligibility.UnitEligibility unit =
            evaluateUnit(testCase, units.get(index), index + 1, units.size(), artifacts);
         evaluated.add(unit);
         for (String issue : unit.issues()) {
            if (!issues.contains(issue)) {
               issues.add(issue);
            }
         }
         switch (unit.eligibility()) {
            case StaticEligibility.FORMAL_ELIGIBLE_GREEN -> anyGreen = true;
            case StaticEligibility.FORMAL_ELIGIBLE_PRODUCT_RED -> anyRed = true;
            case StaticEligibility.BLOCKED -> anyBlocked = true;
            case StaticEligibility.UNIMPLEMENTED -> anyUnimplemented = true;
            default -> throw new IllegalStateException(
               "unexpected unit eligibility " + unit.eligibility());
         }
      }
      String eligibility;
      if (anyBlocked || (anyUnimplemented && (anyGreen || anyRed))) {
         eligibility = StaticEligibility.BLOCKED;
         if (anyUnimplemented && !issues.contains("unit.unimplemented")) {
            issues.add("unit.unimplemented");
         }
      } else if (anyUnimplemented) {
         eligibility = StaticEligibility.UNIMPLEMENTED;
      } else if (anyRed) {
         eligibility = StaticEligibility.FORMAL_ELIGIBLE_PRODUCT_RED;
      } else {
         eligibility = StaticEligibility.FORMAL_ELIGIBLE_GREEN;
      }
      return new StaticEligibility.CaseEligibility(testCase.caseId(), eligibility, evaluated,
         issues);
   }

   private StaticEligibility.UnitEligibility evaluateUnit(CanonicalCase testCase,
                                                          AutomationManifest manifest,
                                                          int index, int total,
                                                          List<ArtifactRef> artifacts) {
      boolean unimplemented =
         AutomationManifest.NOT_IMPLEMENTED.equals(manifest.automationStatus());
      List<String> issues = new ArrayList<>();
      for (ValidationIssue issue : new AutomationManifestValidator().validate(manifest)) {
         add(issues, issue.code());
      }
      if (!unimplemented && !AutomationManifest.caseDigest(testCase)
         .equals(manifest.approvedCaseDigest())) {
         add(issues, "approvedCase.digest");
      }
      if (!unimplemented) {
         issues.addAll(sourceMapping(manifest));
      }
      if (!issues.isEmpty()) {
         return new StaticEligibility.UnitEligibility(manifest.scriptRef(),
            StaticEligibility.BLOCKED, AutomationManifest.NOT_VALIDATED,
            manifest.sourceDigest(), "", "", issues);
      }
      if (unimplemented) {
         return new StaticEligibility.UnitEligibility(manifest.scriptRef(),
            StaticEligibility.UNIMPLEMENTED, AutomationManifest.NOT_VALIDATED,
            manifest.sourceDigest(), "", "", List.of("manifest.notImplemented"));
      }

      DryRun dryRun = dryRun(manifest, artifacts);
      issues.addAll(dryRun.issues());
      if (!issues.isEmpty()) {
         return new StaticEligibility.UnitEligibility(manifest.scriptRef(),
            StaticEligibility.BLOCKED, AutomationManifest.NOT_VALIDATED,
            manifest.sourceDigest(), dryRun.runId(), "", issues);
      }

      RunEvidence evidence = authoringEvidence(manifest);
      TechnicalValidation validation;
      if (workspace == null) {
         validation = TechnicalValidationService.restCase(testCase)
            ? new TechnicalValidation(AutomationManifest.NOT_VALIDATED,
               AutomationManifest.IMPLEMENTED, false, null, evidence.runId(),
               evidence.origin(), evidence.sourceDigest(), evidence.approvedCaseDigest(),
               false, List.of(), manifest.assertionIds(), List.of("review.required"))
            : validator.validate(manifest, evidence);
      } else {
         validation = validator.validateSaved(workspace, testCase, manifest, evidence);
      }
      String validationRef = writeTechnicalValidation(manifest, index, total, validation,
         artifacts);
      String eligibility = switch (validation.status()) {
         case AutomationManifest.VERIFIED_GREEN -> StaticEligibility.FORMAL_ELIGIBLE_GREEN;
         case AutomationManifest.VALIDATED_PRODUCT_RED ->
            StaticEligibility.FORMAL_ELIGIBLE_PRODUCT_RED;
         default -> StaticEligibility.BLOCKED;
      };
      List<String> validationIssues = new ArrayList<>();
      for (String issue : validation.issues()) {
         add(validationIssues, "validation." + issue);
      }
      return new StaticEligibility.UnitEligibility(manifest.scriptRef(), eligibility,
         validation.status(), manifest.sourceDigest(), dryRun.runId(), validationRef,
         validationIssues);
   }

   /**
    * Exact source mapping: the saved source's scenario, assertion and leaf {@code @req} tags must
    * equal the manifest's declared mapping, and each scenario must have an unambiguous criterion
    * relation (one criterion for many assertions or equal cardinality). This is not a count-only
    * heuristic; a partially covered criterion or an inconsistent mapping blocks the unit.
    */
   private List<String> sourceMapping(AutomationManifest manifest) {
      if (workspace == null) {
         return List.of();
      }
      Path source;
      byte[] bytes;
      try {
         source = workspace.resolve(manifest.scriptRef());
         if (!Files.isRegularFile(source)) {
            return List.of("source.missing");
         }
         bytes = Files.readAllBytes(source);
      } catch (IOException | RuntimeException e) {
         return List.of("source.missing");
      }
      if (manifest.sourceDigest().isBlank()
         || !Sha256.a(bytes).equals(manifest.sourceDigest())) {
         return List.of("source.digest");
      }
      SourceTags tags;
      try {
         tags = sourceTags(source, bytes);
      } catch (RuntimeException e) {
         return List.of("source.parse");
      }
      List<String> issues = new ArrayList<>();
      if (!tags.scenarioIds().equals(new LinkedHashSet<>(manifest.scenarioStableIds()))) {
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
      return issues;
   }

   private SourceTags sourceTags(Path source, byte[] bytes) {
      String name = source.getFileName().toString();
      if (name.endsWith(".js")) {
         return jsSourceTags(bytes);
      }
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
         scenarios.add(new ScenarioTags(scenarioId, List.copyOf(assertionIds),
            List.copyOf(criteria)));
      }
      return new SourceTags(List.copyOf(scenarios));
   }

   private SourceTags jsSourceTags(byte[] bytes) {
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
                  throw new IllegalArgumentException("the check carries multiple scenario ids");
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
      List<ScenarioTags> scenarios = scenario.isBlank() ? List.of()
         : List.of(new ScenarioTags(scenario, List.copyOf(assertions),
            List.copyOf(criteria)));
      return new SourceTags(scenarios);
   }

   private static void addUnique(List<String> values, String value) {
      String text = value == null ? "" : value.trim();
      if (!text.isEmpty() && !values.contains(text)) {
         values.add(text);
      }
   }

   private DryRun dryRun(AutomationManifest manifest, List<ArtifactRef> artifacts) {
      List<String> issues = new ArrayList<>();
      String path;
      if (workspace != null) {
         try {
            path = workspace.resolve(manifest.scriptRef()).toString();
         } catch (RuntimeException e) {
            return new DryRun("", List.of("script.path"));
         }
      } else {
         path = manifest.scriptRef();
      }
      SuiteRequest request = SuiteRequest.builder()
         .paths(path)
         .dryRun(true)
         .origin(SuiteRequest.ORIGIN_DRY_RUN)
         .mode(SuiteRequest.MODE_STATIC)
         .caseId(manifest.caseId())
         .approvedCaseDigest(manifest.approvedCaseDigest())
         .sourceDigest(manifest.sourceDigest())
         .build();
      RunRecord record;
      RunEvidence evidence;
      try {
         record = gateway.suite(request);
         evidence = gateway.readEvidence(record.runId());
      } catch (RuntimeException e) {
         return new DryRun("", List.of("dryRun.failed"));
      }
      if (!evidence.dryRun()) {
         add(issues, "dryRun.notDry");
      }
      if (!manifest.sourceDigest().isBlank()
         && !manifest.sourceDigest().equals(evidence.sourceDigest())) {
         add(issues, "dryRun.sourceDigest");
      }
      if (evidence.selectedUnits().isEmpty()) {
         add(issues, "selection.zero");
      } else {
         Set<String> scenarios = new LinkedHashSet<>();
         Set<String> assertions = new LinkedHashSet<>();
         for (RunEvidence.Unit unit : evidence.selectedUnits()) {
            if (!unit.selected()) {
               continue;
            }
            if (!unit.scenarioStableId().isBlank()) {
               scenarios.add(unit.scenarioStableId());
            }
            assertions.addAll(unit.assertionIds());
         }
         for (String scenarioId : manifest.scenarioStableIds()) {
            if (!scenarios.contains(scenarioId)) {
               add(issues, "scenario.notFound:" + scenarioId);
            }
         }
         for (String assertionId : manifest.assertionIds()) {
            if (!assertions.contains(assertionId)) {
               add(issues, "assertion.notAsserted:" + assertionId);
            }
         }
      }
      writeDryRunEvidence(manifest, record.runId(), evidence, artifacts);
      return new DryRun(record.runId(), issues);
   }

   private RunEvidence authoringEvidence(AutomationManifest manifest) {
      if (workspace != null) {
         if (!manifest.evidenceRef().isBlank()) {
            RunEvidence evidence = readEvidenceFile(manifest.evidenceRef());
            if (evidence != null) {
               return evidence;
            }
         }
         String conventional = "automation/evidence/" + safe(manifest.caseId())
            + "-authoring-evidence.json";
         if (!conventional.equals(manifest.evidenceRef())) {
            RunEvidence evidence = readEvidenceFile(conventional);
            if (evidence != null) {
               return evidence;
            }
         }
      }
      if (!manifest.authoringRunIds().isEmpty()) {
         try {
            return gateway.readEvidence(
               manifest.authoringRunIds().get(manifest.authoringRunIds().size() - 1));
         } catch (RuntimeException ignored) {
            // An unreadable authoring run cannot validate the current source.
         }
      }
      return RunEvidence.empty();
   }

   private RunEvidence readEvidenceFile(String relative) {
      try {
         Path path = workspace.resolve(relative);
         if (Files.isRegularFile(path)) {
            return MAPPER.readValue(Files.readAllBytes(path), RunEvidence.class);
         }
      } catch (Exception ignored) {
         // A non-RunEvidence artifact cannot authorize technical validation.
      }
      return null;
   }

   private String writeTechnicalValidation(AutomationManifest manifest, int index, int total,
                                           TechnicalValidation validation,
                                           List<ArtifactRef> artifacts) {
      if (workspace == null) {
         return "";
      }
      String file = total == 1
         ? safe(manifest.caseId()) + "-technical-validation.json"
         : safe(manifest.caseId()) + "-" + index + "-technical-validation.json";
      String relative = VALIDATION_DIRECTORY + "/" + file;
      artifacts.add(workspace.replaceAtomic(relative, json(validation)));
      return relative;
   }

   private void writeDryRunEvidence(AutomationManifest manifest, String runId,
                                    RunEvidence evidence, List<ArtifactRef> artifacts) {
      if (workspace == null || runId.isBlank()) {
         return;
      }
      String relative = DRY_RUN_DIRECTORY + "/" + safe(manifest.caseId()) + "-"
         + safe(runId) + ".json";
      artifacts.add(workspace.replaceAtomic(relative, json(evidence)));
   }

   private ArtifactRef writeChecklist(StaticEligibility eligibility) {
      Map<String, Object> json = new LinkedHashMap<>();
      json.put("schema", StaticEligibility.SCHEMA);
      json.put("approvedCases", eligibility.approvedCases());
      json.put("formalEligibleGreen", eligibility.formalEligibleGreen());
      json.put("formalEligibleProductRed", eligibility.formalEligibleProductRed());
      json.put("formalEligible", eligibility.formalEligible());
      json.put("blocked", eligibility.blocked());
      json.put("unimplemented", eligibility.unimplemented());
      List<Map<String, Object>> cases = new ArrayList<>();
      for (StaticEligibility.CaseEligibility item : eligibility.cases()) {
         Map<String, Object> caseJson = new LinkedHashMap<>();
         caseJson.put("caseId", item.caseId());
         caseJson.put("eligibility", item.eligibility());
         caseJson.put("issues", item.issues());
         List<Map<String, Object>> units = new ArrayList<>();
         for (StaticEligibility.UnitEligibility unit : item.units()) {
            Map<String, Object> unitJson = new LinkedHashMap<>();
            unitJson.put("scriptRef", unit.scriptRef());
            unitJson.put("eligibility", unit.eligibility());
            unitJson.put("technicalStatus", unit.technicalStatus());
            unitJson.put("sourceDigest", unit.sourceDigest());
            unitJson.put("dryRunRunId", unit.dryRunRunId());
            unitJson.put("technicalValidationRef", unit.technicalValidationRef());
            unitJson.put("issues", unit.issues());
            units.add(unitJson);
         }
         caseJson.put("units", units);
         cases.add(caseJson);
      }
      json.put("cases", cases);
      return workspace.replaceAtomic(CHECKLIST, json(json));
   }

   private static byte[] json(Object value) {
      try {
         return (MAPPER.writeValueAsString(value) + "\n")
            .getBytes(StandardCharsets.UTF_8);
      } catch (RuntimeException e) {
         throw new IllegalStateException("cannot serialize static eligibility artifact", e);
      }
   }

   private static void add(List<String> issues, String issue) {
      if (issue != null && !issue.isBlank() && !issues.contains(issue)) {
         issues.add(issue);
      }
   }

   private static String safe(String value) {
      return value.replaceAll("[^A-Za-z0-9._-]", "-");
   }

   private record DryRun(String runId, List<String> issues) {
   }

   private record ScenarioTags(String scenarioId, List<String> assertionIds,
                               List<String> criteria) {
   }

   private record SourceTags(List<ScenarioTags> scenarios) {

      Set<String> scenarioIds() {
         Set<String> ids = new LinkedHashSet<>();
         for (ScenarioTags scenario : scenarios) {
            if (!scenario.scenarioId().isBlank()) {
               ids.add(scenario.scenarioId());
            }
         }
         return ids;
      }

      Set<String> assertionIds() {
         Set<String> ids = new LinkedHashSet<>();
         for (ScenarioTags scenario : scenarios) {
            ids.addAll(scenario.assertionIds());
         }
         return ids;
      }

      Set<String> criteria() {
         Set<String> criteria = new LinkedHashSet<>();
         for (ScenarioTags scenario : scenarios) {
            criteria.addAll(scenario.criteria());
         }
         return criteria;
      }
   }
}
