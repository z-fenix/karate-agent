package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;

/**
 * Persisted approved per-case automation expectations used by read-only report/Bug verification.
 *
 * <p>Task 3 persists {@code automation/manifest.json} when the authoring channel publishes the
 * approved manifest set; when that sidecar is absent, Task 4's persisted
 * {@code automation/validation/static-checklist.json} plus its runner dry-run evidence is the
 * approved mapping. Every unit is retained (1:N case-to-unit), all units must be current and
 * verified, and expected digests/mappings are never taken from the run being reported.</p>
 */
public final class ApprovedEvidenceIndex {

   public static final String MANIFEST_FILE = "automation/manifest.json";
   public static final String MANIFEST_SCHEMA = "karate-test-flow-automation-manifests/v1";
   public static final String CHECKLIST_FILE = "automation/validation/static-checklist.json";
   public static final String DRY_RUN_DIRECTORY = "automation/validation/dry-runs";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final Set<String> VERIFIED = Set.of(
      AutomationManifest.VERIFIED_GREEN, AutomationManifest.VALIDATED_PRODUCT_RED);

   private final Map<String, CaseExpectation> byCase;
   private final List<String> issues;

   private ApprovedEvidenceIndex(Map<String, CaseExpectation> byCase, List<String> issues) {
      this.byCase = Map.copyOf(byCase);
      this.issues = List.copyOf(issues);
   }

   public static ApprovedEvidenceIndex load(Workspace workspace, List<CanonicalCase> canonical,
                                            Set<String> selected) {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(canonical, "canonical");
      Objects.requireNonNull(selected, "selected");
      Map<String, CanonicalCase> cases = new LinkedHashMap<>();
      for (CanonicalCase value : canonical) {
         cases.put(value.caseId(), value);
      }
      Map<String, CaseExpectation> byCase = new LinkedHashMap<>();
      List<String> issues = new ArrayList<>();
      boolean loadedManifests = loadManifests(workspace, cases, selected, byCase, issues);
      if (!loadedManifests) {
         loadChecklistAndDryRuns(workspace, cases, selected, byCase, issues);
      }
      for (String caseId : selected) {
         if (!byCase.containsKey(caseId)) {
            issues.add("approved-expectation.missing:" + caseId);
         }
      }
      return new ApprovedEvidenceIndex(byCase, issues);
   }

   public CaseExpectation forCase(String caseId) {
      return byCase.get(caseId);
   }

   public List<String> issues() {
      return issues;
   }

   /** One verified automation unit for an approved case. */
   public record UnitExpectation(
      String scriptRef,
      String sourceDigest,
      List<String> scenarioStableIds,
      List<String> assertionIds,
      Map<String, List<String>> scenarioAssertions,
      String technicalValidation
   ) {
      public UnitExpectation {
         scriptRef = text(scriptRef);
         sourceDigest = text(sourceDigest);
         scenarioStableIds = List.copyOf(scenarioStableIds == null ? List.of()
            : scenarioStableIds);
         assertionIds = List.copyOf(assertionIds == null ? List.of() : assertionIds);
         Map<String, List<String>> copy = new LinkedHashMap<>();
         if (scenarioAssertions != null) {
            scenarioAssertions.forEach((key, value) -> copy.put(key, List.copyOf(value)));
         }
         scenarioAssertions = Map.copyOf(copy);
         technicalValidation = text(technicalValidation);
      }

      /**
       * True only for the exact approved assertion/scenario pair. When the approved source declares
       * an explicit tag mapping, that mapping is authoritative; a unit with a single scenario is
       * unambiguous. A multi-scenario unit without a parsed approved mapping fails closed.
       */
      public boolean approvesPair(String scenarioStableId, String assertionId) {
         if (scenarioStableId == null || assertionId == null
            || !scenarioStableIds.contains(scenarioStableId)
            || !assertionIds.contains(assertionId)) {
            return false;
         }
         if (!scenarioAssertions.isEmpty()) {
            List<String> assertions = scenarioAssertions.get(scenarioStableId);
            return assertions != null && assertions.contains(assertionId);
         }
         return scenarioStableIds.size() == 1;
      }
   }

   /** Exact approved expectations, possibly spanning multiple automation units. */
   public record CaseExpectation(
      String caseId,
      String approvedCaseDigest,
      String sourceDigest,
      List<String> scenarioStableIds,
      List<String> assertionIds,
      String scriptRef,
      String eligibility,
      List<UnitExpectation> units,
      boolean available,
      List<String> issues
   ) {

      public CaseExpectation {
         scenarioStableIds = List.copyOf(scenarioStableIds == null ? List.of()
            : scenarioStableIds);
         assertionIds = List.copyOf(assertionIds == null ? List.of() : assertionIds);
         units = List.copyOf(units == null ? List.of() : units);
         issues = List.copyOf(issues == null ? List.of() : issues);
      }

      /**
       * Resolve the approved unit for a link/draft. Matching prefers the exact scriptRef and then
       * the exact source digest; ambiguous or absent matches fail closed.
       */
      public UnitExpectation unitFor(String scriptRef, String sourceDigest) {
         List<UnitExpectation> matches = new ArrayList<>();
         for (UnitExpectation unit : units) {
            if (!text(scriptRef).isBlank() && !unit.scriptRef().equals(scriptRef)) {
               continue;
            }
            if (!text(sourceDigest).isBlank()
               && !unit.sourceDigest().equals(sourceDigest)) {
               continue;
            }
            matches.add(unit);
         }
         return matches.size() == 1 ? matches.get(0) : null;
      }
   }

   private static boolean loadManifests(Workspace workspace, Map<String, CanonicalCase> cases,
                                        Set<String> selected,
                                        Map<String, CaseExpectation> byCase,
                                        List<String> issues) {
      Path path = workspace.resolve(MANIFEST_FILE);
      if (!safeRegular(path)) {
         return false;
      }
      Map<String, Object> document;
      try {
         document = readObject(path);
      } catch (RuntimeException e) {
         issues.add("approved-manifest.unreadable");
         return false;
      }
      if (!MANIFEST_SCHEMA.equals(string(document.get("schema")))
         || !(document.get("manifests") instanceof List<?> manifests)) {
         issues.add("approved-manifest.schema");
         return false;
      }
      Map<String, List<UnitExpectation>> units = new LinkedHashMap<>();
      Map<String, List<String>> gaps = new LinkedHashMap<>();
      for (Object element : manifests) {
         if (!(element instanceof Map<?, ?> map)) {
            issues.add("approved-manifest.entry");
            continue;
         }
         // Determine ownership from the safe envelope before validating the rest of the entry:
         // a historical manifest outside the current selected set must not invalidate the report.
         String caseId = string(map.get("caseId"));
         if (caseId.isBlank()) {
            issues.add("approved-manifest.entry.invalid");
            continue;
         }
         if (!selected.contains(caseId)) {
            continue;
         }
         AutomationManifest manifest;
         try {
            manifest = readManifest(map);
         } catch (RuntimeException e) {
            issues.add("approved-manifest.entry.invalid");
            continue;
         }
         CanonicalCase canonical = cases.get(caseId);
         if (canonical == null) {
            issues.add("approved-manifest.case-missing:" + caseId);
            continue;
         }
         List<String> caseGaps = gaps.computeIfAbsent(caseId, key -> new ArrayList<>());
         String currentDigest = AutomationManifest.caseDigest(canonical);
         if (!currentDigest.equals(manifest.approvedCaseDigest())) {
            caseGaps.add("approved-case.revised");
         }
         if (manifest.sourceDigest().isBlank() || manifest.scriptRef().isBlank()) {
            caseGaps.add("approved-source.missing");
         }
         if (manifest.scenarioStableIds().isEmpty()) {
            caseGaps.add("approved-scenario.missing");
         }
         if (manifest.assertionIds().isEmpty()) {
            caseGaps.add("approved-assertion.missing");
         }
         if (!VERIFIED.contains(manifest.technicalValidation())
            || AutomationManifest.NOT_IMPLEMENTED.equals(manifest.automationStatus())) {
            caseGaps.add("approved-unit.not-verified");
         }
         if (!caseGaps.isEmpty()) {
            continue;
         }
         units.computeIfAbsent(caseId, key -> new ArrayList<>())
            .add(new UnitExpectation(manifest.scriptRef(), manifest.sourceDigest(),
               manifest.scenarioStableIds(), manifest.assertionIds(),
               sourceAssertionMapping(workspace, manifest), manifest.technicalValidation()));
      }
      for (String caseId : selected) {
         List<UnitExpectation> caseUnits = units.getOrDefault(caseId, List.of());
         List<String> caseGaps = gaps.getOrDefault(caseId, List.of());
         if (caseUnits.isEmpty()) {
            issues.add("approved-manifest.case-missing:" + caseId);
            byCase.put(caseId, expectation(caseId, cases.get(caseId), "", List.of(),
               caseGaps.isEmpty() ? List.of("approved-unit.missing") : caseGaps, ""));
            continue;
         }
         byCase.put(caseId, expectation(caseId, cases.get(caseId), "", caseUnits,
            caseGaps, ""));
      }
      return true;
   }

   private static void loadChecklistAndDryRuns(Workspace workspace,
                                               Map<String, CanonicalCase> cases,
                                               Set<String> selected,
                                               Map<String, CaseExpectation> byCase,
                                               List<String> issues) {
      Path checklist = workspace.resolve(CHECKLIST_FILE);
      if (!safeRegular(checklist)) {
         return;
      }
      Map<String, Object> document;
      try {
         document = readObject(checklist);
      } catch (RuntimeException e) {
         issues.add("static-eligibility.unreadable");
         return;
      }
      if (!StaticEligibility.SCHEMA.equals(string(document.get("schema")))
         || !(document.get("cases") instanceof List<?> caseList)) {
         issues.add("static-eligibility.schema");
         return;
      }
      for (Object element : caseList) {
         if (!(element instanceof Map<?, ?> map)) {
            continue;
         }
         String caseId = string(map.get("caseId"));
         if (!selected.contains(caseId)) {
            continue;
         }
         CanonicalCase canonical = cases.get(caseId);
         if (canonical == null) {
            continue;
         }
         String currentDigest = AutomationManifest.caseDigest(canonical);
         String eligibility = string(map.get("eligibility"));
         List<UnitExpectation> units = new ArrayList<>();
         List<String> gaps = new ArrayList<>();
         if (map.get("units") instanceof List<?> unitList) {
            for (Object unitElement : unitList) {
               if (!(unitElement instanceof Map<?, ?> unit)) {
                  continue;
               }
               String scriptRef = string(unit.get("scriptRef"));
               String sourceDigest = string(unit.get("sourceDigest"));
               String technicalStatus = string(unit.get("technicalStatus"));
               String dryRunRunId = string(unit.get("dryRunRunId"));
               if (scriptRef.isBlank() || sourceDigest.isBlank()) {
                  gaps.add("approved-source.missing");
               }
               if (!VERIFIED.contains(technicalStatus)) {
                  gaps.add("approved-unit.not-verified");
               }
               if (dryRunRunId.isBlank()) {
                  if (!StaticEligibility.UNIMPLEMENTED.equals(eligibility)) {
                     gaps.add("approved-dry-run.missing");
                  }
                  continue;
               }
               RunEvidence evidence = readDryRun(workspace, caseId, dryRunRunId, sourceDigest,
                  currentDigest, gaps, issues);
               if (evidence != null) {
                  List<String> scenarios = new ArrayList<>();
                  List<String> assertions = new ArrayList<>();
                  Map<String, List<String>> mapping = new LinkedHashMap<>();
                  for (RunEvidence.Unit value : evidence.selectedUnits()) {
                     if (!value.selected()) {
                        continue;
                     }
                     if (!value.caseId().isBlank() && !value.caseId().equals(caseId)) {
                        gaps.add("approved-dry-run.case-mismatch");
                     }
                     if (!value.scenarioStableId().isBlank()
                        && !scenarios.contains(value.scenarioStableId())) {
                        scenarios.add(value.scenarioStableId());
                     }
                     for (String assertionId : value.assertionIds()) {
                        if (!assertions.contains(assertionId)) {
                           assertions.add(assertionId);
                        }
                        if (!value.scenarioStableId().isBlank()) {
                           List<String> mapped = mapping.computeIfAbsent(
                              value.scenarioStableId(), key -> new ArrayList<>());
                           if (!mapped.contains(assertionId)) {
                              mapped.add(assertionId);
                           }
                        }
                     }
                  }
                  if (scenarios.isEmpty() || assertions.isEmpty()) {
                     gaps.add("approved-dry-run.mapping-missing");
                  } else {
                     units.add(new UnitExpectation(scriptRef, sourceDigest, scenarios, assertions,
                        mapping, technicalStatus));
                  }
               }
            }
         }
         byCase.put(caseId, expectation(caseId, canonical, eligibility, units, gaps,
            eligibility));
      }
   }

   private static CaseExpectation expectation(String caseId, CanonicalCase canonical,
                                              String eligibility, List<UnitExpectation> units,
                                              List<String> gaps, String fallbackEligibility) {
      List<UnitExpectation> coalesced = coalesce(units);
      LinkedHashSet<String> scenarios = new LinkedHashSet<>();
      LinkedHashSet<String> assertions = new LinkedHashSet<>();
      LinkedHashSet<String> sources = new LinkedHashSet<>();
      LinkedHashSet<String> scripts = new LinkedHashSet<>();
      for (UnitExpectation unit : coalesced) {
         scenarios.addAll(unit.scenarioStableIds());
         assertions.addAll(unit.assertionIds());
         sources.add(unit.sourceDigest());
         scripts.add(unit.scriptRef());
      }
      String sourceDigest = sources.size() == 1 ? sources.iterator().next() : "";
      String scriptRef = scripts.size() == 1 ? scripts.iterator().next() : "";
      String eligibilityValue = !eligibility.isBlank() ? eligibility : fallbackEligibility;
      return new CaseExpectation(caseId,
         canonical == null ? "" : AutomationManifest.caseDigest(canonical), sourceDigest,
         List.copyOf(scenarios), List.copyOf(assertions), scriptRef, eligibilityValue,
         coalesced, coalesced.size() > 0 && gaps.isEmpty(), List.copyOf(gaps));
   }

   private static List<UnitExpectation> coalesce(List<UnitExpectation> units) {
      Map<String, UnitExpectation> merged = new LinkedHashMap<>();
      for (UnitExpectation unit : units) {
         String key = unit.scriptRef() + "\n" + unit.sourceDigest();
         UnitExpectation existing = merged.get(key);
         if (existing == null) {
            merged.put(key, unit);
            continue;
         }
         LinkedHashSet<String> scenarios = new LinkedHashSet<>(existing.scenarioStableIds());
         scenarios.addAll(unit.scenarioStableIds());
         LinkedHashSet<String> assertions = new LinkedHashSet<>(existing.assertionIds());
         assertions.addAll(unit.assertionIds());
         Map<String, List<String>> mapping = new LinkedHashMap<>();
         for (Map<String, List<String>> source : List.of(existing.scenarioAssertions(),
               unit.scenarioAssertions())) {
            source.forEach((scenario, values) -> {
               List<String> mapped = mapping.computeIfAbsent(scenario,
                  scenarioKey -> new ArrayList<>());
               for (String assertion : values) {
                  if (!mapped.contains(assertion)) {
                     mapped.add(assertion);
                  }
               }
            });
         }
         merged.put(key, new UnitExpectation(unit.scriptRef(), unit.sourceDigest(),
            List.copyOf(scenarios), List.copyOf(assertions), mapping,
            unit.technicalValidation()));
      }
      return List.copyOf(merged.values());
   }

   private static RunEvidence readDryRun(Workspace workspace, String caseId, String runId,
                                         String expectedSourceDigest, String approvedCaseDigest,
                                         List<String> gaps, List<String> issues) {
      String safeCase = safe(caseId);
      String safeRun = safe(runId);
      Path path = workspace.resolve(DRY_RUN_DIRECTORY + "/" + safeCase + "-" + safeRun + ".json");
      if (!safeRegular(path)) {
         gaps.add("approved-dry-run.missing");
         issues.add("approved-dry-run.unreadable:" + caseId);
         return null;
      }
      try {
         byte[] bytes = Files.readAllBytes(path);
         RunEvidence evidence = MAPPER.readValue(bytes, RunEvidence.class);
         if (!SuiteRequest.ORIGIN_DRY_RUN.equals(evidence.origin())
            || !evidence.runId().equals(runId)
            || !approvedCaseDigest.equals(evidence.approvedCaseDigest())
            || (!expectedSourceDigest.isBlank()
               && !expectedSourceDigest.equals(evidence.sourceDigest()))) {
            gaps.add("approved-dry-run.mismatch");
            return null;
         }
         return evidence;
      } catch (IOException | RuntimeException e) {
         gaps.add("approved-dry-run.unreadable");
         return null;
      }
   }

   private static AutomationManifest readManifest(Map<?, ?> map) {
      String automationStatus = string(map.get("automationStatus"));
      String technicalValidation = string(map.get("technicalValidation"));
      if (!AutomationManifest.AUTOMATION_STATUSES.contains(automationStatus)
         || !AutomationManifest.TECHNICAL_VALIDATIONS.contains(technicalValidation)) {
         throw new IllegalArgumentException("manifest status is not approved");
      }
      return new AutomationManifest(string(map.get("caseId")),
         string(map.get("approvedCaseDigest")), string(map.get("scriptRef")),
         strings(map.get("scenarioStableIds")), strings(map.get("requirementCriteria")),
         strings(map.get("assertionIds")), string(map.get("sourceDigest")), automationStatus,
         technicalValidation, string(map.get("evidenceRef")),
         strings(map.get("authoringRunIds")), strings(map.get("limitations")),
         AutomationManifest.RunProjection.empty());
   }

   /**
    * Parses the approved assertion-to-scenario mapping from the exact approved source bytes. The
    * bytes are only accepted when they still match the manifest's approved digest; a failed parse
    * yields an empty mapping (an unambiguous single-scenario unit may still use its declared pair,
    * and a multi-scenario unit without a mapping fails closed).
    */
   private static Map<String, List<String>> sourceAssertionMapping(
      Workspace workspace, AutomationManifest manifest) {
      try {
         Path path = workspace.resolve(manifest.scriptRef());
         if (!safeRegular(path)) {
            return Map.of();
         }
         byte[] bytes = Files.readAllBytes(path);
         if (manifest.sourceDigest().isBlank()
            || !Sha256.a(bytes).equals(manifest.sourceDigest())) {
            return Map.of();
         }
         return SourceBinding.scenarioAssertions(bytes, manifest.scriptRef());
      } catch (IOException | RuntimeException e) {
         return Map.of();
      }
   }

   private static boolean safeRegular(Path path) {
      return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
         && !Files.isSymbolicLink(path);
   }

   private static Map<String, Object> readObject(Path path) {
      try {
         Object parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalStateException(path + " must contain a JSON object");
         }
         Map<String, Object> value = new LinkedHashMap<>();
         map.forEach((key, item) -> value.put(String.valueOf(key), item));
         return value;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read " + path, e);
      }
   }

   private static List<String> strings(Object value) {
      List<String> values = new ArrayList<>();
      if (value instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof String text && !text.isBlank()) {
               values.add(text);
            }
         }
      }
      return List.copyOf(values);
   }

   private static String string(Object value) {
      return value instanceof String text ? text : "";
   }

   private static String text(String value) {
      return value == null ? "" : value;
   }

   public static String safe(String value) {
      return value.replaceAll("[^A-Za-z0-9._-]", "-");
   }
}
