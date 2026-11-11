package io.karatelabs.ext.testflow.stage;

import io.karatelabs.ext.agent.runtime.AgentExtension;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.intake.EvidenceManifest;
import io.karatelabs.ext.testflow.intake.ImageInspectionLedger;
import io.karatelabs.ext.testflow.intake.PrototypeImageToolkit;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * One explicitly requested stage run inside a flow workspace.
 *
 * <p>{@code inputDir} and {@code outputDir} must stay inside the flow workspace, including
 * through symbolic links. The {@link Policy} is trusted Java configuration; it never comes from
 * document or model text.</p>
 */
public record StageContext(
   String flowId,
   String stageRunId,
   Workspace workspace,
   Path inputDir,
   Path outputDir,
   Policy policy
) {

   public StageContext {
      requireNonBlank("flowId", flowId);
      requireNonBlank("stageRunId", stageRunId);
      if (!stageRunId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
         throw new IllegalArgumentException("invalid stageRunId: " + stageRunId);
      }
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(policy, "policy");
      inputDir = confine(workspace, inputDir, "inputDir");
      outputDir = confine(workspace, outputDir, "outputDir");
   }

   /**
    * Dedicated per-run directory below {@link #outputDir()}. Stage tools and completion
    * validation are rooted here so one run cannot read or overwrite another run's artifacts.
    */
   public Path stageOutputDir() {
      return outputDir.resolve(stageRunId);
   }

   static Path confine(Workspace workspace, Path path, String label) {
      Objects.requireNonNull(path, label);
      Path root = realRoot(workspace);
      Path candidate = path.toAbsolutePath().normalize();
      if (!candidate.startsWith(root)) {
         throw new SecurityException(label + " must stay inside the flow workspace: " + path);
      }
      Path existing = candidate;
      while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
         existing = existing.getParent();
      }
      if (existing == null) {
         throw new SecurityException(label + " cannot be resolved inside the flow workspace: " + path);
      }
      Path real;
      try {
         real = existing.toRealPath();
      } catch (IOException e) {
         throw new UncheckedIOException("cannot resolve " + label + ": " + path, e);
      }
      if (!real.startsWith(root)) {
         throw new SecurityException(label + " escapes the flow workspace through a symbolic link: "
            + path);
      }
      return candidate;
   }

   private static Path realRoot(Workspace workspace) {
      try {
         return workspace.root().toRealPath();
      } catch (IOException e) {
         throw new UncheckedIOException("cannot resolve flow workspace: " + workspace.root(), e);
      }
   }

   private static void requireNonBlank(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
   }

   /**
    * Trusted stage configuration: model loop limits, redaction, explicit extensions and the
    * required on-disk outputs. No approval, resume, review, shell or network capability is
    * implicit here; only the supplied restricted extensions bind JavaScript names.
    */
   public record Policy(
      String stage,
      String task,
      String systemPrompt,
      String model,
      int maxIterations,
      int historyWindow,
      long deadlineMillis,
      long budgetTokens,
      UnaryOperator<String> redactor,
      Path transcriptPath,
      List<AgentExtension> extensions,
      List<String> requiredOutputs,
      List<String> requiredEvidenceIds,
      EvidenceManifest evidenceManifest,
      PrototypeImageToolkit imageToolkit,
      ImageInspectionLedger imageLedger,
      SkillRoutingContext routingContext
   ) {

      public Policy {
         routingContext = routingContext == null ? SkillRoutingContext.empty() : routingContext;
         requireNonBlank("stage", stage);
         if (!stage.matches("[A-Za-z][A-Za-z0-9_-]{0,127}")) {
            throw new IllegalArgumentException("invalid stage name: " + stage);
         }
         task = task == null ? "" : task;
         if (maxIterations <= 0) {
            maxIterations = 20;
         }
         if (historyWindow < 0) {
            historyWindow = 0;
         }
         if (deadlineMillis < 0) {
            deadlineMillis = 0;
         }
         if (budgetTokens < 0) {
            budgetTokens = 0;
         }
         redactor = redactor == null ? UnaryOperator.identity() : redactor;
         extensions = List.copyOf(extensions == null ? List.of() : extensions);
         requiredOutputs = List.copyOf(requiredOutputs == null ? List.of() : requiredOutputs);
         requiredEvidenceIds = List.copyOf(
            requiredEvidenceIds == null ? List.of() : requiredEvidenceIds);
         if (requiredOutputs.isEmpty()) {
            throw new IllegalArgumentException(
               "at least one required output is needed for disk-backed stage completion");
         }
         for (String output : requiredOutputs) {
            validateOutputName(output);
         }
         for (String evidenceId : requiredEvidenceIds) {
            requireNonBlank("requiredEvidenceId", evidenceId);
         }
         if ((imageToolkit == null) != (imageLedger == null)) {
            throw new IllegalArgumentException(
               "imageToolkit and imageLedger must be supplied together");
         }
      }

      public static Builder builder() {
         return new Builder();
      }

      private static void validateOutputName(String name) {
         requireNonBlank("required output", name);
         if (name.startsWith("file:") || name.startsWith("classpath:")) {
            throw new IllegalArgumentException("required output must be a relative name: " + name);
         }
         Path path = Path.of(name);
         if (path.isAbsolute()) {
            throw new IllegalArgumentException("required output must be relative: " + name);
         }
         for (Path segment : path) {
            if ("..".equals(segment.toString())) {
               throw new IllegalArgumentException("required output must not escape the output directory: "
                  + name);
            }
         }
      }

      public static final class Builder {
         private String stage = "stage";
         private String task = "";
         private String systemPrompt;
         private String model;
         private int maxIterations = 20;
         private int historyWindow = 1;
         private long deadlineMillis;
         private long budgetTokens;
         private UnaryOperator<String> redactor = UnaryOperator.identity();
         private Path transcriptPath;
         private final List<AgentExtension> extensions = new ArrayList<>();
         private List<String> requiredOutputs = List.of();
         private List<String> requiredEvidenceIds = List.of();
         private EvidenceManifest evidenceManifest;
         private PrototypeImageToolkit imageToolkit;
         private ImageInspectionLedger imageLedger;
         private SkillRoutingContext routingContext = SkillRoutingContext.empty();

         public Builder stage(String stage) {
            this.stage = stage;
            return this;
         }

         public Builder task(String task) {
            this.task = task;
            return this;
         }

         public Builder systemPrompt(String systemPrompt) {
            this.systemPrompt = systemPrompt;
            return this;
         }

         public Builder model(String model) {
            this.model = model;
            return this;
         }

         public Builder maxIterations(int maxIterations) {
            this.maxIterations = maxIterations;
            return this;
         }

         public Builder historyWindow(int historyWindow) {
            this.historyWindow = historyWindow;
            return this;
         }

         public Builder deadlineMillis(long deadlineMillis) {
            this.deadlineMillis = deadlineMillis;
            return this;
         }

         public Builder budgetTokens(long budgetTokens) {
            this.budgetTokens = budgetTokens;
            return this;
         }

         public Builder redactor(UnaryOperator<String> redactor) {
            this.redactor = redactor;
            return this;
         }

         public Builder transcriptPath(Path transcriptPath) {
            this.transcriptPath = transcriptPath;
            return this;
         }

         public Builder addExtension(AgentExtension extension) {
            this.extensions.add(Objects.requireNonNull(extension, "extension"));
            return this;
         }

         public Builder requiredOutputs(List<String> requiredOutputs) {
            this.requiredOutputs = requiredOutputs;
            return this;
         }

         public Builder requiredEvidenceIds(List<String> requiredEvidenceIds) {
            this.requiredEvidenceIds = requiredEvidenceIds;
            return this;
         }

         public Builder evidenceManifest(EvidenceManifest evidenceManifest) {
            this.evidenceManifest = evidenceManifest;
            return this;
         }

         public Builder imageToolkit(PrototypeImageToolkit imageToolkit) {
            this.imageToolkit = imageToolkit;
            return this;
         }

         public Builder imageLedger(ImageInspectionLedger imageLedger) {
            this.imageLedger = imageLedger;
            return this;
         }

         public Builder routingContext(SkillRoutingContext routingContext) {
            this.routingContext = Objects.requireNonNull(routingContext, "routingContext");
            return this;
         }

         public Policy build() {
            return new Policy(stage, task, systemPrompt, model, maxIterations, historyWindow,
               deadlineMillis, budgetTokens, redactor, transcriptPath, extensions, requiredOutputs,
               requiredEvidenceIds, evidenceManifest, imageToolkit, imageLedger, routingContext);
         }
      }
   }
}
