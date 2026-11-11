package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.common.Json;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A request to run exactly one auxiliary analysis workflow.
 *
 * <p>{@code flowId} is optional; when null the service creates a fresh analysis-only flow. A
 * {@code formal_run} request must name a real persisted formal-failure artifact in a main flow as
 * {@code <sourceFlowId>:failures/<file>.json}; a {@code user_supplied} request must not carry a
 * formal-failure reference. {@code inputs} is untrusted explicit data and can never supply
 * approvals, run/case association or a {@code formal_run} evidence origin.</p>
 */
public record AnalysisRequest(
   String flowId,
   AnalysisKind workflowKind,
   Map<String, Object> inputs,
   String triggerOrigin,
   String formalFailureRef,
   io.karatelabs.ext.testflow.core.ArtifactLimits limits
) {
   public AnalysisRequest(String flowId, AnalysisKind kind, Map<String, Object> inputs,
                          String triggerOrigin, String formalFailureRef) {
      this(flowId, kind, inputs, triggerOrigin, formalFailureRef,
         io.karatelabs.ext.testflow.core.ArtifactLimits.defaults());
   }

   private static final Pattern FLOW_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");

   public AnalysisRequest {
      if (flowId != null && !FLOW_ID.matcher(flowId).matches()) {
         throw new IllegalArgumentException("invalid analysis flowId: " + flowId);
      }
      Objects.requireNonNull(workflowKind, "workflowKind");
      Objects.requireNonNull(limits, "limits");
      io.karatelabs.ext.testflow.core.InputBudget.check(inputs, limits);
      Map<String, Object> copy = new LinkedHashMap<>();
      if (inputs != null) {
         Object value = Json.copy(inputs, true, false);
         if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("analysis inputs must be a JSON object");
         }
         map.forEach((key, item) -> copy.put(String.valueOf(key), freeze(item)));
      }
      inputs = Collections.unmodifiableMap(copy);
      if (!AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(triggerOrigin)
         && !AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(triggerOrigin)) {
         throw new IllegalArgumentException(
            "analysis triggerOrigin must be formal_run or user_supplied, not " + triggerOrigin);
      }
      if (AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(triggerOrigin)
         && formalFailureRef != null) {
         throw new IllegalArgumentException(
            "a user-supplied analysis must not claim a formal failure reference");
      }
      if (AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(triggerOrigin)
         && (formalFailureRef == null || formalFailureRef.isBlank())) {
         throw new IllegalArgumentException(
            "a formal_run analysis requires a bound formal failure reference");
      }
   }
   private static Object freeze(Object value) {
      if (value instanceof Map<?, ?> map) {
         Map<String, Object> copy = new LinkedHashMap<>();
         map.forEach((key,item) -> copy.put((String) key, freeze(item)));
         return Collections.unmodifiableMap(copy);
      }
      if (value instanceof java.util.List<?> list) return list.stream().map(AnalysisRequest::freeze).toList();
      return value;
   }

   /** Exact immutable prepared request identity, including derived envelope inputs and policy. */
   public String bindingDigest() {
      Map<String,Object> binding = new LinkedHashMap<>();
      binding.put("flowId", flowId); binding.put("workflowKind", workflowKind.wireName());
      binding.put("inputs", inputs); binding.put("triggerOrigin", triggerOrigin);
      binding.put("formalFailureRef", formalFailureRef); binding.put("limits", limits.toString());
      return io.karatelabs.ext.common.Sha256.a(Json.of(binding).toString());
   }
}
