package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.Workspace;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Input to one formal execution batch.
 *
 * <p>The request carries the Workspace and the authored automation manifests only. It is
 * deliberately not a permit: the current T approval, selected case ids, execution policy, current
 * canonical cases, exact saved source bytes and static eligibility are all re-read and recomputed
 * inside {@link FormalExecutionService} at the trusted flow/store boundary. A caller cannot supply
 * a precomputed {@link StaticEligibility}, {@link TechnicalValidation}, {@link RunEvidence},
 * confirmation token or serialized checklist to authorize a run.</p>
 */
public record ExecutionRequest(
   Workspace workspace,
   List<AutomationManifest> manifests,
   String configVersion,
   Map<String, String> props
) {

   public ExecutionRequest {
      workspace = Objects.requireNonNull(workspace, "workspace");
      List<AutomationManifest> manifestCopy = new ArrayList<>(
         Objects.requireNonNull(manifests, "manifests"));
      for (AutomationManifest manifest : manifestCopy) {
         Objects.requireNonNull(manifest, "manifests must not contain null values");
      }
      manifests = List.copyOf(manifestCopy);
      configVersion = configVersion == null ? "" : configVersion;
      Map<String, String> propsCopy = new LinkedHashMap<>();
      Objects.requireNonNull(props, "props").forEach((key, value) -> {
         if (key == null || key.isBlank() || value == null) {
            throw new IllegalArgumentException("props must contain nonblank string values");
         }
         propsCopy.put(key, value);
      });
      props = Map.copyOf(propsCopy);
   }

   public static Builder builder() {
      return new Builder();
   }

   /** Mutable builder; {@link #build()} applies all validation. */
   public static final class Builder {

      private Workspace workspace;
      private List<AutomationManifest> manifests = List.of();
      private String configVersion = "";
      private Map<String, String> props = Map.of();

      private Builder() {
      }

      public Builder workspace(Workspace value) {
         this.workspace = value;
         return this;
      }

      public Builder manifests(List<AutomationManifest> value) {
         this.manifests = value == null ? List.of() : List.copyOf(value);
         return this;
      }

      public Builder configVersion(String value) {
         this.configVersion = value;
         return this;
      }

      public Builder props(Map<String, String> value) {
         this.props = value == null ? Map.of() : Map.copyOf(value);
         return this;
      }

      public ExecutionRequest build() {
         return new ExecutionRequest(workspace, manifests, configVersion, props);
      }
   }
}
