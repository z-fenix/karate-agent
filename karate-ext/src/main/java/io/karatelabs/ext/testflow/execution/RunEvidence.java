package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.testflow.core.ArtifactRef;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Evidence from one real, settled run of an authored unit.
 *
 * <p>This is the shared run-evidence model produced by authoring (Task 3) and consumed by
 * final-source technical validation and formal accounting (Task 4). It deliberately keeps
 * <em>selected</em> and <em>executed</em> scenario units separate, and records assertion outcomes
 * as executed expected/actual evidence rather than inferring them from source text, a click, a
 * locator or a {@code Robot.step}. A dry run, an unfinished run or a run of different source bytes
 * is described as such and can never be read as assertion proof.</p>
 *
 * <p>Strings are never {@code null}; lists and the attribute map are copied and immutable. All
 * provenance is explicit: the run origin/terminal state, the exact source and approved-case
 * digests, target/environment/provider evidence, artifact references and the dry-run/model flags.
 * The schema is versioned so Task 4 can make a reviewed compatible extension without creating a
 * duplicate type.</p>
 */
public record RunEvidence(
   String schema,
   String runId,
   String origin,
   String mode,
   String terminalStatus,
   boolean settled,
   boolean dryRun,
   boolean modelInvoked,
   boolean cleanReset,
   boolean simulated,
   String sourceDigest,
   String approvedCaseDigest,
   TargetEvidence target,
   List<Unit> selectedUnits,
   List<Unit> executedUnits,
   List<AssertionOutcome> assertions,
   List<ArtifactRef> artifacts,
   Map<String, Object> attributes
) {

   public static final String SCHEMA = "karate-test-flow-run-evidence/v1";

   public static final String ORIGIN_AUTHORING = "authoring";
   public static final String ORIGIN_FORMAL = "formal";
   public static final String ORIGIN_RECORDING = "recording";
   public static final String ORIGIN_CAPTURED = "captured-dom";
   public static final String ORIGIN_STATIC = "static";

   public static final String STATUS_PASSED = "passed";
   public static final String STATUS_FAILED = "failed";
   public static final String STATUS_STOPPED = "stopped";
   public static final String STATUS_TERMINATED = "terminated";
   public static final String STATUS_BLOCKED = "blocked";
   public static final String STATUS_INTERRUPTED = "interrupted";
   public static final String STATUS_EMPTY = "empty";
   public static final String STATUS_UNKNOWN = "unknown";
   public static final String STATUS_CAPTURED = "captured";
   public static final Set<String> TERMINAL_STATUSES = Set.of(
      STATUS_PASSED, STATUS_FAILED, STATUS_STOPPED, STATUS_TERMINATED, STATUS_BLOCKED,
      STATUS_INTERRUPTED, STATUS_EMPTY, STATUS_UNKNOWN, STATUS_CAPTURED);

   public static final String KIND_ASSERTION = "assertion";
   public static final String KIND_STEP = "step";

   private static final String DIGEST = "[0-9a-f]{64}";

   public RunEvidence {
      schema = required("schema", schema);
      if (!SCHEMA.equals(schema)) {
         throw new IllegalArgumentException("run evidence schema must be " + SCHEMA);
      }
      runId = text(runId);
      origin = required("origin", origin);
      mode = text(mode);
      terminalStatus = required("terminalStatus", terminalStatus);
      if (!TERMINAL_STATUSES.contains(terminalStatus)) {
         throw new IllegalArgumentException(
            "terminalStatus must be one of " + TERMINAL_STATUSES + ": " + terminalStatus);
      }
      sourceDigest = optionalDigest("sourceDigest", sourceDigest);
      approvedCaseDigest = optionalDigest("approvedCaseDigest", approvedCaseDigest);
      target = Objects.requireNonNull(target, "target");
      selectedUnits = units("selectedUnits", selectedUnits);
      executedUnits = units("executedUnits", executedUnits);
      assertions = assertions(assertions);
      artifacts = artifacts(artifacts);
      attributes = immutableMap(attributes);
   }

   /** A run that produced no evidence at all. It is never green and satisfies no assertion. */
   public static RunEvidence empty() {
      return new RunEvidence(SCHEMA, "", ORIGIN_STATIC, "", STATUS_EMPTY, true, false, false,
         false, false, "", "", TargetEvidence.none(), List.of(), List.of(), List.of(), List.of(),
         Map.of());
   }

   /**
    * True only for a settled, clean-reset, non-simulated, non-dry run of the given exact source
    * bytes that reached a terminal passed/failed state. Captured DOM evidence, dry runs,
    * simulations, stopped/interrupted/unknown runs and a different source are never proof.
    */
   public boolean sourceBoundTo(String digest) {
      return settled && !dryRun && !simulated && cleanReset
         && (STATUS_PASSED.equals(terminalStatus) || STATUS_FAILED.equals(terminalStatus))
         && sha256(sourceDigest) && sourceDigest.equals(digest);
   }

   /** True only when this is a real executed run, not a capture or simulation. */
   public boolean realRun() {
      return settled && !dryRun && !simulated && cleanReset;
   }

   public boolean hasExecutedAssertion() {
      return !executedAssertionIds().isEmpty();
   }

   public Set<String> executedAssertionIds() {
      Set<String> ids = new LinkedHashSet<>();
      for (AssertionOutcome outcome : assertions) {
         if (outcome.actualAssertion()) {
            ids.add(outcome.assertionId());
         }
      }
      return Set.copyOf(ids);
   }

   public Set<String> selectedScenarioStableIds() {
      Set<String> ids = new LinkedHashSet<>();
      for (Unit unit : selectedUnits) {
         if (!unit.scenarioStableId().isBlank()) {
            ids.add(unit.scenarioStableId());
         }
      }
      return Set.copyOf(ids);
   }

   public Set<String> executedScenarioStableIds() {
      Set<String> ids = new LinkedHashSet<>();
      for (Unit unit : executedUnits) {
         if (unit.executed() && !unit.scenarioStableId().isBlank()) {
            ids.add(unit.scenarioStableId());
         }
      }
      return Set.copyOf(ids);
   }

   /**
    * A scenario unit as selected by the approved case and, separately, as actually executed by the
    * run. {@code selected=true, executed=false} is a skipped/unreached unit, not a pass.
    */
   public record Unit(
      String caseId,
      String scenarioStableId,
      boolean selected,
      boolean executed,
      List<String> assertionIds,
      String status
   ) {

      public Unit {
         caseId = text(caseId);
         scenarioStableId = text(scenarioStableId);
         status = text(status);
         List<String> copy = new ArrayList<>(
            Objects.requireNonNull(assertionIds, "assertionIds"));
         for (String assertionId : copy) {
            if (assertionId == null || assertionId.isBlank()) {
               throw new IllegalArgumentException("assertionIds must not contain blank ids");
            }
         }
         assertionIds = List.copyOf(copy);
      }
   }

   /**
    * One assertion outcome observed by the runner. Only {@code kind=assertion} with
    * {@code executed=true} and explicit expected/actual evidence can satisfy an approved
    * assertion; steps, clicks and locator actions use {@code kind=step} and never do.
    */
   public record AssertionOutcome(
      String assertionId,
      String caseId,
      String scenarioStableId,
      String kind,
      String status,
      boolean executed,
      String expected,
      String actual,
      String failedStep,
      String evidenceRef
   ) {

      public AssertionOutcome {
         assertionId = text(assertionId);
         caseId = text(caseId);
         scenarioStableId = text(scenarioStableId);
         kind = text(kind);
         status = text(status);
         expected = expected == null ? "" : expected;
         actual = actual == null ? "" : actual;
         failedStep = text(failedStep);
         evidenceRef = text(evidenceRef);
      }

      public boolean actualAssertion() {
         return KIND_ASSERTION.equals(kind) && executed && !assertionId.isBlank()
            && (!expected.isEmpty() || !actual.isEmpty());
      }
   }

   /**
    * Explicit target/provider/navigation evidence. A relative host, a mobile driver or a page that
    * was never reached cannot be represented as successful desktop Web navigation.
    */
   public record TargetEvidence(
      String environment,
      String url,
      String provider,
      boolean navigationReached,
      String reachedUrl,
      String reachedTitle
   ) {

      public TargetEvidence {
         environment = text(environment);
         url = text(url);
         provider = text(provider);
         reachedUrl = text(reachedUrl);
         reachedTitle = text(reachedTitle);
      }

      public static TargetEvidence none() {
         return new TargetEvidence("", "", "", false, "", "");
      }
   }

   private static List<Unit> units(String name, List<Unit> values) {
      List<Unit> copy = new ArrayList<>(Objects.requireNonNull(values, name));
      for (Unit unit : copy) {
         if (unit == null) {
            throw new IllegalArgumentException(name + " must not contain null units");
         }
      }
      return List.copyOf(copy);
   }

   private static List<AssertionOutcome> assertions(List<AssertionOutcome> values) {
      List<AssertionOutcome> copy = new ArrayList<>(
         Objects.requireNonNull(values, "assertions"));
      for (AssertionOutcome outcome : copy) {
         if (outcome == null) {
            throw new IllegalArgumentException("assertions must not contain null outcomes");
         }
      }
      return List.copyOf(copy);
   }

   private static List<ArtifactRef> artifacts(List<ArtifactRef> values) {
      List<ArtifactRef> copy = new ArrayList<>(Objects.requireNonNull(values, "artifacts"));
      for (ArtifactRef artifact : copy) {
         if (artifact == null) {
            throw new IllegalArgumentException("artifacts must not contain null references");
         }
      }
      return List.copyOf(copy);
   }

   private static Map<String, Object> immutableMap(Map<String, Object> values) {
      Objects.requireNonNull(values, "attributes");
      Map<String, Object> copy = new LinkedHashMap<>();
      values.forEach((key, value) -> copy.put(required("attribute key", key), value));
      return Map.copyOf(copy);
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
      return value;
   }

   private static String text(String value) {
      return value == null ? "" : value;
   }

   private static String optionalDigest(String name, String value) {
      String text = text(value);
      if (!text.isEmpty() && !text.matches(DIGEST)) {
         throw new IllegalArgumentException(name + " must be 64 lowercase hexadecimal characters");
      }
      return text;
   }

   private static boolean sha256(String value) {
      return value != null && value.matches(DIGEST);
   }
}
