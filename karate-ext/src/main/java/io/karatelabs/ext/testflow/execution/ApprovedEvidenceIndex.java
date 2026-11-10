package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.ArtifactRef;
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
import java.util.stream.Stream;
import tools.jackson.databind.json.JsonMapper;

/**
 * Persisted approved per-case automation expectations used by read-only report/Bug verification.
 *
 * <p>Task 3 persists {@code automation/manifest.json} when the authoring channel publishes the
 * approved manifest set; when that legacy sidecar is absent, Task 4's persisted
 * {@code automation/validation/static-checklist.json} plus its runner dry-run evidence is the
 * approved mapping. Expected source/case digests and required scenario/assertion IDs are never
 * taken from the run being reported.</p>
 */
public final class ApprovedEvidenceIndex {

   public static final String MANIFEST_FILE = "automation/manifest.json";
   public static final String MANIFEST_SCHEMA = "karate-test-flow-automation-manifests/v1";
   public static final String CHECKLIST_FILE = "automation/validation/static-checklist.json";
   public static final String DRY_RUN_DIRECTORY = "automation/validation/dry-runs";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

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

   /**
    * Exact approved expectation for one case. {@code available=false} means the report/Bug path
    * must stay pending/incomplete rather than trusting the run's own claims.
    */
   public record CaseExpectation(
      String caseId,
      String approvedCaseDigest,
      String sourceDigest,
      List<String> scenarioStableIds,
      List<String> assertionIds,
      String scriptRef,
      String eligibility,
      boolean available,
      List<String> issues
   ) {

      public CaseExpectation {
         scenarioStableIds = List.copyOf(scenarioStableIds == null ? List.of()
            : scenarioStableIds);
         assertionIds = List.copyOf(assertionIds == null ? List.of() : assertionIds);
         issues = List.copyOf(issues == null ? List.of() : issues);
      }

      public static CaseExpectation unavailable(String caseId, String issue) {
         return new CaseExpectation(caseId, "", "", List.of(), List.of(), "", "", false,
            List.of(issue));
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
      // A manifest set is authoritative; every selected case must be present and exact.
      for (Object element : manifests) {
         if (!(element instanceof Map<?, ?> map)) {
            issues.add("approved-manifest.entry");
            continue;
         }
         AutomationManifest manifest;
         try {
            manifest = readManifest(map);
         } catch (RuntimeException e) {
            issues.add("approved-manifest.entry.invalid");
            continue;
         }
         CanonicalCase canonical = cases.get(manifest.caseId());
         if (canonical == null || !selected.contains(manifest.caseId())) {
            issues.add("approved-manifest.unselected:" + manifest.caseId());
            continue;
         }
         String digest = AutomationManifest.caseDigest(canonical);
         List<String> gaps = new ArrayList<>();
         if (!digest.equals(manifest.approvedCaseDigest())) {
            gaps.add("approved-case.revised");
         }
         if (manifest.sourceDigest().isBlank()) {
            gaps.add("approved-source.missing");
         }
         if (manifest.scenarioStableIds().isEmpty()) {
            gaps.add("approved-scenario.missing");
         }
         if (manifest.assertionIds().isEmpty()) {
            gaps.add("approved-assertion.missing");
         }
         byCase.put(manifest.caseId(), new CaseExpectation(manifest.caseId(), digest,
            manifest.sourceDigest(), manifest.scenarioStableIds(), manifest.assertionIds(),
            manifest.scriptRef(), "", gaps.isEmpty(), gaps));
      }
      for (String caseId : selected) {
         if (!byCase.containsKey(caseId)) {
            issues.add("approved-manifest.case-missing:" + caseId);
         }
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
         String eligibility = string(map.get("eligibility"));
         List<String> scenarios = new ArrayList<>();
         List<String> assertions = new ArrayList<>();
         Set<String> sourceDigests = new LinkedHashSet<>();
         List<String> gaps = new ArrayList<>();
         if (map.get("units") instanceof List<?> units) {
            for (Object unitElement : units) {
               if (!(unitElement instanceof Map<?, ?> unit)) {
                  continue;
               }
               String sourceDigest = string(unit.get("sourceDigest"));
               if (!sourceDigest.isBlank()) {
                  sourceDigests.add(sourceDigest);
               }
               String dryRunRunId = string(unit.get("dryRunRunId"));
               if (dryRunRunId.isBlank()) {
                  if (!StaticEligibility.UNIMPLEMENTED.equals(eligibility)) {
                     gaps.add("approved-dry-run.missing");
                  }
                  continue;
               }
               RunEvidence evidence = readDryRun(workspace, caseId, dryRunRunId, sourceDigest,
                  gaps, issues);
               if (evidence != null) {
                  for (RunEvidence.Unit value : evidence.selectedUnits()) {
                     if (value.selected() && !value.scenarioStableId().isBlank()
                        && !scenarios.contains(value.scenarioStableId())) {
                        scenarios.add(value.scenarioStableId());
                     }
                     if (value.selected()) {
                        for (String assertionId : value.assertionIds()) {
                           if (!assertions.contains(assertionId)) {
                              assertions.add(assertionId);
                           }
                        }
                     }
                  }
               }
            }
         }
         if (sourceDigests.size() > 1) {
            gaps.add("approved-source.conflict");
         }
         if (scenarios.isEmpty() && !StaticEligibility.UNIMPLEMENTED.equals(eligibility)) {
            gaps.add("approved-scenario.missing");
         }
         if (assertions.isEmpty() && !StaticEligibility.UNIMPLEMENTED.equals(eligibility)) {
            gaps.add("approved-assertion.missing");
         }
         String digest = AutomationManifest.caseDigest(canonical);
         String source = sourceDigests.size() == 1 ? sourceDigests.iterator().next() : "";
         byCase.put(caseId, new CaseExpectation(caseId, digest, source, scenarios, assertions,
            "", eligibility, gaps.isEmpty(), gaps));
      }
   }

   private static RunEvidence readDryRun(Workspace workspace, String caseId, String runId,
                                         String expectedSourceDigest, List<String> gaps,
                                         List<String> issues) {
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
      return new AutomationManifest(string(map.get("caseId")),
         string(map.get("approvedCaseDigest")), string(map.get("scriptRef")),
         strings(map.get("scenarioStableIds")), strings(map.get("requirementCriteria")),
         strings(map.get("assertionIds")), string(map.get("sourceDigest")),
         stringOr(map.get("automationStatus"), AutomationManifest.IMPLEMENTED),
         stringOr(map.get("technicalValidation"), AutomationManifest.NOT_VALIDATED),
         string(map.get("evidenceRef")), strings(map.get("authoringRunIds")),
         strings(map.get("limitations")),
         AutomationManifest.RunProjection.empty());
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

   private static String stringOr(Object value, String fallback) {
      String text = string(value);
      return text.isBlank() ? fallback : text;
   }

   public static String safe(String value) {
      return value.replaceAll("[^A-Za-z0-9._-]", "-");
   }
}
