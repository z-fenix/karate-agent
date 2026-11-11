package io.karatelabs.ext.testflow.analysis.regression;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One explicitly supplied regression scenario from a release, API, requirement or Bug-fix change.
 *
 * <p>{@code module} and {@code scenario} are caller-supplied explicit data. A vague change text
 * never produces a scenario; only a module the caller actually named (or an explicit API path) may
 * become a row. {@code relation} is one of {@link #DIRECT}, {@link #IMPACTED}, {@link #INFERRED} or
 * {@link #UNCONFIRMED}; an inferred relation never becomes a fact. {@code risk}, when supplied, can
 * only raise the deterministic policy floor.</p>
 */
public record RegressionScenario(
   String module,
   String scenario,
   String triggerReason,
   String relation,
   String testSuggestion,
   String risk
) {

   public static final String DIRECT = "direct";
   public static final String IMPACTED = "impacted";
   public static final String INFERRED = "inferred";
   public static final String UNCONFIRMED = "unconfirmed";
   public static final List<String> RELATIONS = List.of(
      DIRECT, IMPACTED, INFERRED, UNCONFIRMED);
   public static final List<String> RISKS = List.of("P0", "P1", "P2", "P3");

   public RegressionScenario {
      Objects.requireNonNull(module, "module");
      if (module.isBlank()) {
         throw new IllegalArgumentException("regression scenario module must not be blank");
      }
      Objects.requireNonNull(scenario, "scenario");
      if (scenario.isBlank()) {
         throw new IllegalArgumentException("regression scenario name must not be blank");
      }
      if (relation != null && !RELATIONS.contains(relation)) {
         throw new IllegalArgumentException(
            "regression scenario relation must be one of " + RELATIONS + ", not " + relation);
      }
      if (risk != null && !RISKS.contains(risk)) {
         throw new IllegalArgumentException(
            "regression scenario risk must be one of " + RISKS + ", not " + risk);
      }
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("module", module);
      value.put("scenario", scenario);
      value.put("triggerReason", triggerReason);
      value.put("relation", relation);
      value.put("testSuggestion", testSuggestion);
      value.put("risk", risk);
      return value;
   }

   public static RegressionScenario fromMap(Map<String, Object> value) {
      return new RegressionScenario(string(value.get("module")),
         string(value.get("scenario")), string(value.get("triggerReason")),
         string(value.get("relation")), string(value.get("testSuggestion")),
         string(value.get("risk")));
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }
}
