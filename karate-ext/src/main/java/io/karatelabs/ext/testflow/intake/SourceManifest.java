package io.karatelabs.ext.testflow.intake;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic inventory of explicit Markdown documents and optional auxiliary text inputs.
 * The manifest contains no timestamps: the same inputs always produce byte-identical content.
 */
public record SourceManifest(
   String schema,
   String flowId,
   List<SourceDocument> documents,
   List<AuxiliaryInput> auxiliaryInputs
) {

   public static final String SCHEMA = "karate-test-flow-source/v1";

   public SourceManifest {
      requireNonBlank("schema", schema);
      requireNonBlank("flowId", flowId);
      documents = List.copyOf(documents == null ? List.of() : documents);
      auxiliaryInputs = List.copyOf(auxiliaryInputs == null ? List.of() : auxiliaryInputs);
   }

   public SourceDocument document(String path) {
      for (SourceDocument document : documents) {
         if (document.path().equals(path)) {
            return document;
         }
      }
      return null;
   }

   public Map<String, Object> toMap() {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("schema", schema);
      map.put("flowId", flowId);
      map.put("documents", documents.stream().map(SourceDocument::toMap).toList());
      map.put("auxiliaryInputs", auxiliaryInputs.stream().map(AuxiliaryInput::toMap).toList());
      return map;
   }

   public record SourceDocument(
      String path,
      String sha256,
      long size,
      String title,
      List<Heading> headings,
      List<Section> sections
   ) {

      public SourceDocument {
         requireNonBlank("path", path);
         if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("document sha256 must be 64 lowercase hexadecimal characters");
         }
         if (size < 0) {
            throw new IllegalArgumentException("document size must not be negative");
         }
         requireNonBlank("title", title);
         headings = List.copyOf(headings == null ? List.of() : headings);
         sections = List.copyOf(sections == null ? List.of() : sections);
      }

      public Map<String, Object> toMap() {
         Map<String, Object> map = new LinkedHashMap<>();
         map.put("path", path);
         map.put("sha256", sha256);
         map.put("size", size);
         map.put("title", title);
         map.put("headings", headings.stream().map(Heading::toMap).toList());
         map.put("sections", sections.stream().map(Section::toMap).toList());
         return map;
      }
   }

   public record Heading(int level, String text, int line) {

      public Heading {
         if (level < 1 || level > 6) {
            throw new IllegalArgumentException("heading level must be between 1 and 6");
         }
         requireNonBlank("text", text);
         if (line < 1) {
            throw new IllegalArgumentException("heading line must be positive");
         }
      }

      public Map<String, Object> toMap() {
         Map<String, Object> map = new LinkedHashMap<>();
         map.put("level", level);
         map.put("text", text);
         map.put("line", line);
         return map;
      }
   }

   public record Section(String sectionId, String title, int level, int line, int endLine) {

      public Section {
         requireNonBlank("sectionId", sectionId);
         requireNonBlank("title", title);
         if (level < 1 || level > 6) {
            throw new IllegalArgumentException("section level must be between 1 and 6");
         }
         if (line < 1) {
            throw new IllegalArgumentException("section line must be positive");
         }
         if (endLine < line) {
            throw new IllegalArgumentException("section endLine must not precede line");
         }
      }

      public Map<String, Object> toMap() {
         Map<String, Object> map = new LinkedHashMap<>();
         map.put("sectionId", sectionId);
         map.put("title", title);
         map.put("level", level);
         map.put("line", line);
         map.put("endLine", endLine);
         return map;
      }
   }

   public record AuxiliaryInput(String path, String format, String sha256, long size) {

      public static final Set<String> FORMATS = Set.of("txt", "json", "csv", "yaml", "yml", "proto", "feature");

      public AuxiliaryInput {
         requireNonBlank("path", path);
         if (format == null || !FORMATS.contains(format)) {
            throw new IllegalArgumentException("unsupported auxiliary input format: " + format);
         }
         if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("auxiliary input sha256 must be 64 lowercase hexadecimal characters");
         }
         if (size < 0) {
            throw new IllegalArgumentException("auxiliary input size must not be negative");
         }
      }

      public Map<String, Object> toMap() {
         Map<String, Object> map = new LinkedHashMap<>();
         map.put("path", path);
         map.put("format", format);
         map.put("sha256", sha256);
         map.put("size", size);
         return map;
      }
   }

   public static String formatOf(String fileName) {
      int dot = fileName.lastIndexOf('.');
      if (dot < 0 || dot == fileName.length() - 1) {
         return null;
      }
      String extension = fileName.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
      return AuxiliaryInput.FORMATS.contains(extension) ? extension : null;
   }

   private static void requireNonBlank(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
   }
}
