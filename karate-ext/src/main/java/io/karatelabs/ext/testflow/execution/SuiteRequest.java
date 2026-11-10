package io.karatelabs.ext.testflow.execution;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One explicit request to execute a suite through {@link RunGateway}.
 *
 * <p>The request is not an authorization: it carries the exact current final source digest,
 * approved-case digest, origin/mode and target/provider/environment evidence so the gateway and
 * later consumers can bind what actually ran. A caller may leave optional metadata blank for a
 * parse-only dry run; a formal or validation request must supply the exact final source digest.</p>
 */
public record SuiteRequest(
   String runId,
   List<String> paths,
   List<String> tags,
   String env,
   Map<String, String> props,
   boolean dryRun,
   boolean formal,
   String origin,
   String mode,
   String caseId,
   String approvedCaseDigest,
   String sourceDigest,
   String target,
   String provider,
   String environment,
   String configVersion,
   String mockPolicy,
   String browser,
   String protocol,
   boolean navigationReached,
   String reachedUrl,
   boolean cleanReset
) {

   public static final String ORIGIN_DRY_RUN = "dry-run";
   public static final String ORIGIN_AUTHORING = "authoring";
   public static final String ORIGIN_FORMAL = "formal";

   public static final String MODE_STATIC = "static";
   public static final String MODE_AUTHORING = "authoring";
   public static final String MODE_FORMAL = "formal";

   private static final String DIGEST = "[0-9a-f]{64}";

   public SuiteRequest {
      runId = text(runId);
      List<String> pathCopy = new ArrayList<>(Objects.requireNonNull(paths, "paths"));
      if (pathCopy.isEmpty()) {
         throw new IllegalArgumentException("paths must contain at least one suite path");
      }
      for (String path : pathCopy) {
         if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("paths must not contain blank values");
         }
      }
      paths = List.copyOf(pathCopy);
      tags = copyText("tags", tags);
      env = text(env);
      Map<String, String> propsCopy = new LinkedHashMap<>();
      Objects.requireNonNull(props, "props").forEach((key, value) -> {
         if (key == null || key.isBlank() || value == null) {
            throw new IllegalArgumentException("props must contain nonblank string values");
         }
         propsCopy.put(key, value);
      });
      props = Map.copyOf(propsCopy);
      origin = required("origin", origin);
      mode = required("mode", mode);
      caseId = text(caseId);
      approvedCaseDigest = digest("approvedCaseDigest", approvedCaseDigest);
      sourceDigest = digest("sourceDigest", sourceDigest);
      target = text(target);
      provider = text(provider);
      environment = text(environment);
      configVersion = text(configVersion);
      mockPolicy = text(mockPolicy);
      browser = text(browser);
      protocol = text(protocol);
      reachedUrl = text(reachedUrl);
   }

   /** The single script path when this request selects exactly one unit. */
   public String scriptRef() {
      return paths.size() == 1 ? paths.get(0) : "";
   }

   public static Builder builder() {
      return new Builder();
   }

   public static Builder dryRun(String path, String caseId, String approvedCaseDigest,
                                String sourceDigest) {
      return builder().paths(List.of(path)).dryRun(true).origin(ORIGIN_DRY_RUN)
         .mode(MODE_STATIC).caseId(caseId).approvedCaseDigest(approvedCaseDigest)
         .sourceDigest(sourceDigest);
   }

   private static List<String> copyText(String name, List<String> values) {
      List<String> copy = new ArrayList<>(Objects.requireNonNull(values, name));
      for (String value : copy) {
         if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not contain blank values");
         }
      }
      return List.copyOf(copy);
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

   private static String digest(String name, String value) {
      String text = text(value);
      if (!text.isEmpty() && !text.matches(DIGEST)) {
         throw new IllegalArgumentException(name + " must be 64 lowercase hexadecimal characters");
      }
      return text;
   }

   /** Mutable builder for the value record; {@link #build()} applies all validation. */
   public static final class Builder {

      private String runId = "";
      private List<String> paths = List.of();
      private List<String> tags = List.of();
      private String env = "";
      private Map<String, String> props = Map.of();
      private boolean dryRun;
      private boolean formal;
      private String origin = "";
      private String mode = "";
      private String caseId = "";
      private String approvedCaseDigest = "";
      private String sourceDigest = "";
      private String target = "";
      private String provider = "";
      private String environment = "";
      private String configVersion = "";
      private String mockPolicy = "";
      private String browser = "";
      private String protocol = "";
      private boolean navigationReached;
      private String reachedUrl = "";
      private boolean cleanReset;

      private Builder() {
      }

      public Builder runId(String value) {
         this.runId = value;
         return this;
      }

      public Builder paths(String... values) {
         this.paths = values == null ? List.of() : List.of(values);
         return this;
      }

      public Builder paths(List<String> values) {
         this.paths = values == null ? List.of() : List.copyOf(values);
         return this;
      }

      public Builder tags(List<String> values) {
         this.tags = values == null ? List.of() : List.copyOf(values);
         return this;
      }

      public Builder env(String value) {
         this.env = value;
         return this;
      }

      public Builder props(Map<String, String> values) {
         this.props = values == null ? Map.of() : Map.copyOf(values);
         return this;
      }

      public Builder dryRun(boolean value) {
         this.dryRun = value;
         return this;
      }

      public Builder formal(boolean value) {
         this.formal = value;
         return this;
      }

      public Builder origin(String value) {
         this.origin = value;
         return this;
      }

      public Builder mode(String value) {
         this.mode = value;
         return this;
      }

      public Builder caseId(String value) {
         this.caseId = value;
         return this;
      }

      public Builder approvedCaseDigest(String value) {
         this.approvedCaseDigest = value;
         return this;
      }

      public Builder sourceDigest(String value) {
         this.sourceDigest = value;
         return this;
      }

      public Builder target(String value) {
         this.target = value;
         return this;
      }

      public Builder provider(String value) {
         this.provider = value;
         return this;
      }

      public Builder environment(String value) {
         this.environment = value;
         return this;
      }

      public Builder configVersion(String value) {
         this.configVersion = value;
         return this;
      }

      public Builder mockPolicy(String value) {
         this.mockPolicy = value;
         return this;
      }

      public Builder browser(String value) {
         this.browser = value;
         return this;
      }

      public Builder protocol(String value) {
         this.protocol = value;
         return this;
      }

      public Builder navigationReached(boolean value) {
         this.navigationReached = value;
         return this;
      }

      public Builder reachedUrl(String value) {
         this.reachedUrl = value;
         return this;
      }

      public Builder cleanReset(boolean value) {
         this.cleanReset = value;
         return this;
      }

      public SuiteRequest build() {
         return new SuiteRequest(runId, paths, tags, env, props, dryRun, formal, origin, mode,
            caseId, approvedCaseDigest, sourceDigest, target, provider, environment,
            configVersion, mockPolicy, browser, protocol, navigationReached, reachedUrl,
            cleanReset);
      }
   }
}
