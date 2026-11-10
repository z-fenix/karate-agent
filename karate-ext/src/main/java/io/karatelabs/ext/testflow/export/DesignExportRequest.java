package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * One explicit offline design-export request.
 *
 * <p>The request carries the exact current R approval, the workspace and the requested formats.
 * It never carries case text, audit conclusions or caller evidence: the exporter derives the
 * canonical document, durable design binding and persisted audit from the workspace and fails
 * closed when they are missing, stale or tampered.</p>
 */
public record DesignExportRequest(
   Workspace workspace,
   ApprovalRecord approval,
   String outputDir,
   Set<Format> formats
) {

   public static final String DEFAULT_OUTPUT_DIR = "reports/design";

   /** The independent offline formats that share one canonical case set. */
   public enum Format {
      JSON,
      MARKDOWN,
      HTML,
      XLSX,
      OUTLINE,
      OPML,
      MINDMAP
   }

   public DesignExportRequest {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(approval, "approval");
      outputDir = outputDir == null || outputDir.isBlank()
         ? DEFAULT_OUTPUT_DIR : outputDir;
      validateOutputDir(outputDir);
      if (formats == null || formats.isEmpty()) {
         throw new IllegalArgumentException("at least one export format is required");
      }
      formats = Set.copyOf(formats);
   }

   public static DesignExportRequest all(Workspace workspace, ApprovalRecord approval) {
      return new DesignExportRequest(workspace, approval, DEFAULT_OUTPUT_DIR,
         EnumSet.of(Format.JSON, Format.MARKDOWN, Format.HTML, Format.XLSX,
            Format.OUTLINE, Format.MINDMAP));
   }

   public static DesignExportRequest of(Workspace workspace, ApprovalRecord approval,
                                        String outputDir, Set<Format> formats) {
      return new DesignExportRequest(workspace, approval, outputDir, formats);
   }

   public boolean includes(Format format) {
      return formats.contains(format);
   }

   public Path outputPath() {
      return workspace.resolve(outputDir);
   }

   public Path outputFile(String fileName) {
      if (fileName == null || fileName.isBlank() || fileName.contains("/")
         || fileName.contains("\\") || ".".equals(fileName) || "..".equals(fileName)) {
         throw new IllegalArgumentException("invalid export file name: " + fileName);
      }
      return workspace.resolve(outputDir + "/" + fileName);
   }

   private static void validateOutputDir(String value) {
      if (value.startsWith("/") || value.startsWith("\\") || value.contains("\\")
         || value.contains("..") || value.startsWith("file:") || value.startsWith("classpath:")) {
         throw new IllegalArgumentException(
            "outputDir must be a safe workspace-relative directory: " + value);
      }
      for (String segment : value.split("/")) {
         if (segment.isBlank() || ".".equals(segment) || "..".equals(segment)) {
            throw new IllegalArgumentException(
               "outputDir must be a safe workspace-relative directory: " + value);
         }
      }
   }
}
