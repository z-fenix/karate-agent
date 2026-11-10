package io.karatelabs.ext.testflow.core;

/**
 * Hard safety ceilings for artifacts. The defaults are the maximum values later stages may
 * use; a later task may tighten them but must not silently raise them.
 */
public record ArtifactLimits(
   int maxFiles,
   long maxImageBytes,
   long maxImagePixels,
   long maxWorkbookBytes,
   int maxArchiveExpansionRatio,
   long maxStageOutputBytes,
   int maxAttachments
) {

   public static final int DEFAULT_MAX_FILES = 1000;
   public static final long DEFAULT_MAX_IMAGE_BYTES = 10L * 1024 * 1024;
   public static final long DEFAULT_MAX_IMAGE_PIXELS = 40_000_000L;
   public static final long DEFAULT_MAX_WORKBOOK_BYTES = 25L * 1024 * 1024;
   public static final int DEFAULT_MAX_ARCHIVE_EXPANSION_RATIO = 100;
   public static final long DEFAULT_MAX_STAGE_OUTPUT_BYTES = 50L * 1024 * 1024;
   public static final int DEFAULT_MAX_ATTACHMENTS = 200;

   private static final ArtifactLimits DEFAULTS = new ArtifactLimits(
      DEFAULT_MAX_FILES,
      DEFAULT_MAX_IMAGE_BYTES,
      DEFAULT_MAX_IMAGE_PIXELS,
      DEFAULT_MAX_WORKBOOK_BYTES,
      DEFAULT_MAX_ARCHIVE_EXPANSION_RATIO,
      DEFAULT_MAX_STAGE_OUTPUT_BYTES,
      DEFAULT_MAX_ATTACHMENTS
   );

   public ArtifactLimits {
      requireRange("maxFiles", maxFiles, DEFAULT_MAX_FILES);
      requireRange("maxImageBytes", maxImageBytes, DEFAULT_MAX_IMAGE_BYTES);
      requireRange("maxImagePixels", maxImagePixels, DEFAULT_MAX_IMAGE_PIXELS);
      requireRange("maxWorkbookBytes", maxWorkbookBytes, DEFAULT_MAX_WORKBOOK_BYTES);
      requireRange("maxArchiveExpansionRatio", maxArchiveExpansionRatio, DEFAULT_MAX_ARCHIVE_EXPANSION_RATIO);
      requireRange("maxStageOutputBytes", maxStageOutputBytes, DEFAULT_MAX_STAGE_OUTPUT_BYTES);
      requireRange("maxAttachments", maxAttachments, DEFAULT_MAX_ATTACHMENTS);
   }

   public static ArtifactLimits defaults() {
      return DEFAULTS;
   }

   private static void requireRange(String name, long value, long ceiling) {
      if (value <= 0) {
         throw new IllegalArgumentException(name + " must be positive");
      }
      if (value > ceiling) {
         throw new IllegalArgumentException(name + " must not exceed the default ceiling of " + ceiling);
      }
   }
}
