package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

/**
 * Safe, deterministic, JVM-only XLSX writing and package inspection.
 *
 * <p>Every text value is written as an inline string cell, never as a formula, so a product answer
 * such as {@code =HYPERLINK(...)} stays inert data. The writer uses fixed ZIP timestamps and a
 * fixed part order, which makes the bytes deterministic for identical input. The reader-side
 * inspector refuses oversized workbooks, dangerous entry names, encrypted/OLE containers, macro
 * parts, external links and suspicious ZIP expansion before any workbook parser sees the bytes.</p>
 *
 * <p>No macro, formula, external link or network resource is ever evaluated.</p>
 */
public final class XlsxSupport {

   public static final int STYLE_NORMAL = 0;
   public static final int STYLE_TITLE = 1;
   public static final int STYLE_SUBTITLE = 2;
   public static final int STYLE_HEADER = 3;
   public static final int STYLE_WRAP = 4;
   public static final int STYLE_WARNING = 5;

   public static final String WARNING_FILL = "FFFFC7CE";

   private static final int MAX_SHEET_NAME = 31;
   public static final int DEFAULT_FILE_NAME_BYTES = 200;
   private static final int MAX_DEDUP_ATTEMPTS = 10_000;
   private static final long MIN_EXPANDED_CEILING = 4L * 1024 * 1024;
   private static final LocalDateTime ZIP_TIME = LocalDateTime.of(1980, 1, 1, 0, 0, 0);
   private static final Set<String> RESERVED_NAMES = Set.of(
      "con", "prn", "aux", "nul",
      "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
      "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");

   private XlsxSupport() {
   }

   public record Cell(String text, int style) {

      public Cell {
         text = text == null ? "" : text;
      }

      public static Cell text(String text) {
         return new Cell(text, STYLE_WRAP);
      }

      public static Cell empty(int style) {
         return new Cell("", style);
      }
   }

   public record Row(List<Cell> cells) {

      public Row {
         cells = List.copyOf(cells);
      }

      public static Row row(int style, String... values) {
         List<Cell> cells = new ArrayList<>();
         if (values != null) {
            for (String value : values) {
               cells.add(new Cell(value, style));
            }
         }
         return new Row(cells);
      }
   }

   /** One data-validation dropdown over a cell range. */
   public record Validation(String sqref, String formula1) {

      public Validation {
         Objects.requireNonNull(sqref, "sqref");
         Objects.requireNonNull(formula1, "formula1");
         if (sqref.isBlank() || formula1.isBlank()) {
            throw new IllegalArgumentException("validation range and formula must not be blank");
         }
      }
   }

   public record Sheet(
      String name,
      int frozenRows,
      List<Row> rows,
      List<Double> columnWidths,
      String autoFilter,
      List<Validation> dataValidations
   ) {

      public Sheet {
         Objects.requireNonNull(name, "name");
         if (name.isBlank()) {
            throw new IllegalArgumentException("sheet name must not be blank");
         }
         if (name.length() > MAX_SHEET_NAME) {
            throw new IllegalArgumentException(
               "sheet name must not exceed " + MAX_SHEET_NAME + " characters: " + name);
         }
         if (frozenRows < 0) {
            throw new IllegalArgumentException("frozenRows must not be negative");
         }
         rows = List.copyOf(rows);
         columnWidths = List.copyOf(columnWidths);
         dataValidations = List.copyOf(dataValidations);
      }
   }

   public record Workbook(List<Sheet> sheets) {

      public Workbook {
         sheets = List.copyOf(sheets);
         if (sheets.isEmpty()) {
            throw new IllegalArgumentException("a workbook needs at least one sheet");
         }
         Set<String> names = new LinkedHashSet<>();
         for (Sheet sheet : sheets) {
            if (!names.add(sheet.name())) {
               throw new IllegalArgumentException("duplicate sheet name: " + sheet.name());
            }
         }
      }
   }

   /** A list validation formula with Excel list-literal quoting. */
   public static String listFormula(String... values) {
      return "\"" + String.join(",", values) + "\"";
   }

   public static Row row(int style, String... values) {
      return Row.row(style, values);
   }

   public static byte[] write(Workbook workbook) {
      Objects.requireNonNull(workbook, "workbook");
      try {
         ByteArrayOutputStream bytes = new ByteArrayOutputStream();
         try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            zip.setLevel(Deflater.DEFAULT_COMPRESSION);
            put(zip, "[Content_Types].xml", contentTypes(workbook.sheets()));
            put(zip, "_rels/.rels", rootRelationships());
            put(zip, "xl/workbook.xml", workbookXml(workbook.sheets()));
            put(zip, "xl/_rels/workbook.xml.rels", workbookRelationships(workbook.sheets()));
            put(zip, "xl/styles.xml", stylesXml());
            for (int index = 0; index < workbook.sheets().size(); index++) {
               put(zip, "xl/worksheets/sheet" + (index + 1) + ".xml",
                  sheetXml(workbook.sheets().get(index)));
            }
         }
         return bytes.toByteArray();
      } catch (IOException e) {
         throw new UncheckedIOException("cannot write workbook", e);
      }
   }

   public static ArtifactRef writeAtomic(Path target, byte[] bytes, ArtifactLimits limits) {
      Objects.requireNonNull(target, "target");
      requireWorkbookSize(bytes, limits);
      Path absolute = target.toAbsolutePath().normalize();
      Path parent = absolute.getParent();
      if (parent == null) {
         throw new IllegalArgumentException("workbook target must have a parent directory");
      }
      if (Files.isSymbolicLink(absolute)) {
         throw new IllegalArgumentException("refusing to overwrite a symbolic link: " + absolute);
      }
      try {
         Files.createDirectories(parent);
         Path temp = Files.createTempFile(parent, ".xlsx-", ".tmp");
         try {
            Files.write(temp, bytes, StandardOpenOption.TRUNCATE_EXISTING);
            try {
               Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING,
                  StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
               Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING);
            }
         } finally {
            Files.deleteIfExists(temp);
         }
         return new ArtifactRef(absolute.toString(), Sha256.a(bytes), bytes.length);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot write workbook: " + absolute, e);
      }
   }

   /**
    * Write a new file in a directory, appending {@code -1}, {@code -2}, ... on collision. The fully
    * written bytes go to a private temporary file first and are then published without replacing an
    * existing name, so a failed write can never leave a truncated chosen artifact behind.
    */
   public static ArtifactRef writeUnique(Path directory, String fileName, byte[] bytes,
                                         ArtifactLimits limits) {
      Objects.requireNonNull(directory, "directory");
      Objects.requireNonNull(fileName, "fileName");
      requireWorkbookSize(bytes, limits);
      validateFileName(fileName);
      Path root = directory.toAbsolutePath().normalize();
      try {
         Files.createDirectories(root);
         Path requested = root.resolve(fileName);
         Path temp = Files.createTempFile(root, ".xlsx-", ".tmp");
         try {
            Files.write(temp, bytes, StandardOpenOption.TRUNCATE_EXISTING);
            for (int attempt = 0; attempt < MAX_DEDUP_ATTEMPTS; attempt++) {
               Path candidate = attempt == 0
                  ? requested : deduplicatedName(requested, attempt);
               if (Files.exists(candidate, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                  continue;
               }
               try {
                  Files.move(temp, candidate);
                  return new ArtifactRef(candidate.toString(), Sha256.a(bytes), bytes.length);
               } catch (FileAlreadyExistsException e) {
                  // A concurrent writer won the race; try the next deduplicated name.
               }
            }
            throw new IllegalStateException(
               "could not find a free artifact name for " + fileName);
         } finally {
            Files.deleteIfExists(temp);
         }
      } catch (IOException e) {
         throw new UncheckedIOException("cannot write workbook: " + directory, e);
      }
   }

   public static byte[] readValidated(Path file, ArtifactLimits limits) {
      Objects.requireNonNull(file, "file");
      try {
         if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("workbook is not a regular file: " + file);
         }
         long size = Files.size(file);
         if (size > limits.maxWorkbookBytes()) {
            throw new IllegalArgumentException("workbook exceeds the configured size limit: "
               + size + " > " + limits.maxWorkbookBytes());
         }
         byte[] bytes = Files.readAllBytes(file);
         validatePackage(bytes, limits);
         return bytes;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read workbook: " + file, e);
      }
   }

   /**
    * Inspect an XLSX ZIP container through the same central-directory view the workbook parser
    * consumes. Every central entry is fully read (size and CRC checked), then the local headers are
    * scanned in order and cross-checked against the central names, sizes and CRCs. A crafted
    * local/central disagreement, duplicate central entry or dangerous normalized path alias is
    * rejected before any workbook parser sees the bytes.
    */
   public static void validatePackage(byte[] bytes, ArtifactLimits limits) {
      Objects.requireNonNull(bytes, "bytes");
      Objects.requireNonNull(limits, "limits");
      if (bytes.length == 0) {
         throw new IllegalArgumentException("workbook is empty");
      }
      if (bytes.length > limits.maxWorkbookBytes()) {
         throw new IllegalArgumentException("workbook exceeds the configured size limit: "
            + bytes.length + " > " + limits.maxWorkbookBytes());
      }
      if (isOleContainer(bytes)) {
         throw new IllegalArgumentException(
            "encrypted or legacy OLE workbooks are not accepted; provide a plain .xlsx file");
      }

      long maxExpanded = Math.min(limits.maxStageOutputBytes(),
         Math.max(MIN_EXPANDED_CEILING, limits.maxWorkbookBytes() * 4L));
      Path temp = null;
      try {
         temp = Files.createTempFile("karate-xlsx-inspect-", ".zip");
         Files.write(temp, bytes, StandardOpenOption.TRUNCATE_EXISTING);
         CentralDirectory central = validateCentralDirectory(temp, limits, bytes.length,
            maxExpanded);
         crossCheckLocalHeaders(bytes, central.entries(), limits, maxExpanded);
      } catch (IOException e) {
         throw new IllegalArgumentException("invalid workbook ZIP: " + e.getMessage(), e);
      } finally {
         if (temp != null) {
            try {
               Files.deleteIfExists(temp);
            } catch (IOException ignored) {
               // Best-effort cleanup of the inspection copy.
            }
         }
      }
   }

   private static CentralDirectory validateCentralDirectory(Path temp, ArtifactLimits limits,
                                                            long compressedSize,
                                                            long maxExpanded) {
      List<CentralEntry> entries = new ArrayList<>();
      Set<String> names = new HashSet<>();
      ByteArrayOutputStream contentTypes = new ByteArrayOutputStream();
      long totalExpanded = 0;
      try (ZipFile zip = ZipFile.builder().setPath(temp).get()) {
         var enumeration = zip.getEntries();
         while (enumeration.hasMoreElements()) {
            ZipArchiveEntry entry = enumeration.nextElement();
            if (entries.size() + 1 > limits.maxFiles()) {
               throw new IllegalArgumentException("workbook has too many ZIP entries: "
                  + (entries.size() + 1) + " > " + limits.maxFiles());
            }
            String name = validateEntryName(entry.getName());
            if (!names.add(name)) {
               throw new IllegalArgumentException("duplicate ZIP entry: " + name);
            }
            if (isDangerousPart(name)) {
               throw new IllegalArgumentException(
                  "workbook contains a disallowed macro or external-link part: " + name);
            }
            if (entry.getGeneralPurposeBit().usesEncryption()) {
               throw new IllegalArgumentException(
                  "encrypted workbook ZIP entries are not accepted: " + name);
            }
            long declaredSize = entry.getSize();
            long centralCrc = entry.getCrc();
            long actualSize = 0;
            CRC32 actualCrc = new CRC32();
            byte[] buffer = new byte[8192];
            try (var stream = zip.getInputStream(entry)) {
               int read;
               while ((read = stream.read(buffer)) != -1) {
                  actualSize += read;
                  totalExpanded += read;
                  if (totalExpanded > maxExpanded) {
                     throw new IllegalArgumentException(
                        "workbook expands beyond the configured limit: " + totalExpanded
                           + " > " + maxExpanded);
                  }
                  actualCrc.update(buffer, 0, read);
                  if (isContentTypes(name) && contentTypes.size() < 2 * 1024 * 1024) {
                     contentTypes.write(buffer, 0, read);
                  }
               }
            }
            if (declaredSize >= 0 && actualSize != declaredSize) {
               throw new IllegalArgumentException(
                  "central directory size mismatch for " + name + ": declared "
                     + declaredSize + " but read " + actualSize);
            }
            if (centralCrc >= 0 && actualCrc.getValue() != centralCrc) {
               throw new IllegalArgumentException(
                  "central directory CRC mismatch for " + name);
            }
            entries.add(new CentralEntry(name, actualSize, actualCrc.getValue()));
         }
      } catch (IOException e) {
         throw new IllegalArgumentException("invalid workbook ZIP: " + e.getMessage(), e);
      }

      if (entries.isEmpty()) {
         throw new IllegalArgumentException("workbook ZIP has no entries");
      }
      if (!names.contains("[Content_Types].xml")) {
         throw new IllegalArgumentException("workbook is missing [Content_Types].xml");
      }
      if (!names.contains("xl/workbook.xml")) {
         throw new IllegalArgumentException("workbook is missing xl/workbook.xml");
      }
      String types = contentTypes.toString(StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
      if (types.contains("vbaproject") || types.contains("macroenabled")) {
         throw new IllegalArgumentException("macro-enabled workbooks are not accepted");
      }
      long ratioLimit = (long) limits.maxArchiveExpansionRatio() * Math.max(1, compressedSize);
      if (totalExpanded > ratioLimit) {
         throw new IllegalArgumentException(
            "workbook ZIP expansion ratio is suspicious: " + totalExpanded
               + " > ratio limit " + ratioLimit);
      }
      return new CentralDirectory(List.copyOf(entries));
   }

   /**
    * Local headers are the view a streaming reader sees. They must match the central directory
    * exactly, otherwise a crafted package could pass validation under one name and be parsed under
    * another.
    */
   private static void crossCheckLocalHeaders(byte[] bytes, List<CentralEntry> centralEntries,
                                              ArtifactLimits limits, long maxExpanded) {
      long totalExpanded = 0;
      int index = 0;
      try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes),
           StandardCharsets.UTF_8)) {
         ZipEntry local;
         while ((local = zip.getNextEntry()) != null) {
            if (index >= centralEntries.size()) {
               throw new IllegalArgumentException(
                  "local header count exceeds the central directory");
            }
            CentralEntry expected = centralEntries.get(index);
            if (!expected.name().equals(local.getName())) {
               throw new IllegalArgumentException(
                  "local header name does not match central directory at entry " + index
                     + ": local=" + local.getName() + ", central=" + expected.name());
            }
            long actualSize = 0;
            CRC32 actualCrc = new CRC32();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = zip.read(buffer)) != -1) {
               actualSize += read;
               totalExpanded += read;
               if (totalExpanded > maxExpanded) {
                  throw new IllegalArgumentException(
                     "workbook expands beyond the configured limit in local headers: "
                        + totalExpanded + " > " + maxExpanded);
               }
               actualCrc.update(buffer, 0, read);
            }
            if (actualSize != expected.size()) {
               throw new IllegalArgumentException(
                  "local header size does not match central directory for "
                     + expected.name() + ": local=" + actualSize
                     + ", central=" + expected.size());
            }
            if (actualCrc.getValue() != expected.crc()) {
               throw new IllegalArgumentException(
                  "local header content does not match central CRC for " + expected.name());
            }
            zip.closeEntry();
            index++;
         }
      } catch (ZipException e) {
         throw new IllegalArgumentException(
            "invalid or encrypted local workbook ZIP header: " + e.getMessage(), e);
      } catch (IOException e) {
         throw new IllegalArgumentException(
            "invalid local workbook ZIP header: " + e.getMessage(), e);
      }
      if (index != centralEntries.size()) {
         throw new IllegalArgumentException(
            "central directory has entries with no matching local header");
      }
   }

   private record CentralEntry(String name, long size, long crc) {
   }

   private record CentralDirectory(List<CentralEntry> entries) {
   }

   /**
    * Sanitize a report-derived file name. Path separators, Windows-reserved characters, control
    * characters, repeated dots and surrounding dots/underscores cannot escape the target directory.
    * The default budget is {@link #DEFAULT_FILE_NAME_BYTES} UTF-8 bytes.
    */
   public static String safeFileName(String text, String fallback) {
      return safeFileName(text, fallback, DEFAULT_FILE_NAME_BYTES);
   }

   /**
    * Sanitize and truncate a file name to a UTF-8 byte budget. Truncation walks code points, so a
    * supplementary character is never split into an invalid surrogate half.
    */
   public static String safeFileName(String text, String fallback, int maxUtf8Bytes) {
      if (maxUtf8Bytes < 1) {
         throw new IllegalArgumentException("file name byte budget must be positive");
      }
      String safe = text == null ? "" : text;
      safe = safe.replaceAll("[\\p{Cntrl}\\\\/:*?\"<>|\\s]+", "_");
      safe = safe.replaceAll("\\.{2,}", "_");
      safe = safe.replaceAll("_+", "_");
      safe = safe.replaceAll("^[._]+|[._]+$", "");
      safe = truncateUtf8(safe, maxUtf8Bytes);
      safe = safe.replaceAll("[._]+$", "");
      if (safe.isBlank()) {
         String fallbackText = fallback == null || fallback.isBlank() ? "需求" : fallback;
         safe = truncateUtf8(fallbackText, maxUtf8Bytes);
         safe = safe.replaceAll("[._]+$", "");
      }
      if (RESERVED_NAMES.contains(safe.toLowerCase(Locale.ROOT))) {
         safe = "_" + safe;
      }
      if (utf8Length(safe) > maxUtf8Bytes) {
         safe = truncateUtf8(safe, maxUtf8Bytes);
      }
      return safe;
   }

   /** UTF-8 length of a string without allocating the encoded array. */
   public static int utf8Length(String value) {
      int bytes = 0;
      for (int offset = 0; offset < value.length(); ) {
         int codePoint = value.codePointAt(offset);
         offset += Character.charCount(codePoint);
         bytes += utf8Bytes(codePoint);
      }
      return bytes;
   }

   private static String truncateUtf8(String value, int maxUtf8Bytes) {
      StringBuilder truncated = new StringBuilder(value.length());
      int bytes = 0;
      for (int offset = 0; offset < value.length(); ) {
         int codePoint = value.codePointAt(offset);
         int length = utf8Bytes(codePoint);
         if (bytes + length > maxUtf8Bytes) {
            break;
         }
         truncated.appendCodePoint(codePoint);
         bytes += length;
         offset += Character.charCount(codePoint);
      }
      return truncated.toString();
   }

   private static int utf8Bytes(int codePoint) {
      if (codePoint <= 0x7F) {
         return 1;
      }
      if (codePoint <= 0x7FF) {
         return 2;
      }
      if (codePoint <= 0xFFFF) {
         return 3;
      }
      return 4;
   }

   // ---- package parts ----

   private static byte[] contentTypes(List<Sheet> sheets) {
      StringBuilder xml = new StringBuilder(header());
      xml.append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">")
         .append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>")
         .append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
         .append("<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>")
         .append("<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>");
      for (int index = 0; index < sheets.size(); index++) {
         xml.append("<Override PartName=\"/xl/worksheets/sheet").append(index + 1)
            .append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>");
      }
      return xml.append("</Types>").toString().getBytes(StandardCharsets.UTF_8);
   }

   private static byte[] rootRelationships() {
      String xml = header()
         + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
         + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>"
         + "</Relationships>";
      return xml.getBytes(StandardCharsets.UTF_8);
   }

   private static byte[] workbookXml(List<Sheet> sheets) {
      StringBuilder xml = new StringBuilder(header());
      xml.append("<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" ")
         .append("xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">")
         .append("<sheets>");
      for (int index = 0; index < sheets.size(); index++) {
         xml.append("<sheet name=\"").append(xml(sheets.get(index).name()))
            .append("\" sheetId=\"").append(index + 1)
            .append("\" r:id=\"rId").append(index + 1).append("\"/>");
      }
      return xml.append("</sheets></workbook>").toString().getBytes(StandardCharsets.UTF_8);
   }

   private static byte[] workbookRelationships(List<Sheet> sheets) {
      StringBuilder xml = new StringBuilder(header());
      xml.append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">");
      for (int index = 0; index < sheets.size(); index++) {
         xml.append("<Relationship Id=\"rId").append(index + 1)
            .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet")
            .append(index + 1).append(".xml\"/>");
      }
      xml.append("<Relationship Id=\"rId").append(sheets.size() + 1)
         .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>");
      return xml.append("</Relationships>").toString().getBytes(StandardCharsets.UTF_8);
   }

   private static byte[] stylesXml() {
      String xml = header()
         + "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">"
         + "<fonts count=\"4\">"
         + "<font><sz val=\"11\"/><color theme=\"1\"/><name val=\"Calibri\"/><family val=\"2\"/></font>"
         + "<font><b/><sz val=\"16\"/><color rgb=\"FF1F4E78\"/><name val=\"Calibri\"/></font>"
         + "<font><b/><sz val=\"11\"/><color rgb=\"FF1F4E78\"/><name val=\"Calibri\"/></font>"
         + "<font><sz val=\"10\"/><color rgb=\"FF666666\"/><name val=\"Calibri\"/></font>"
         + "</fonts>"
         + "<fills count=\"4\">"
         + "<fill><patternFill patternType=\"none\"/></fill>"
         + "<fill><patternFill patternType=\"gray125\"/></fill>"
         + "<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFD9EAF7\"/><bgColor indexed=\"64\"/></patternFill></fill>"
         + "<fill><patternFill patternType=\"solid\"><fgColor rgb=\"" + WARNING_FILL + "\"/><bgColor indexed=\"64\"/></patternFill></fill>"
         + "</fills>"
         + "<borders count=\"2\">"
         + "<border><left/><right/><top/><bottom/><diagonal/></border>"
         + "<border><left style=\"thin\"><color rgb=\"FFBFBFBF\"/></left>"
         + "<right style=\"thin\"><color rgb=\"FFBFBFBF\"/></right>"
         + "<top style=\"thin\"><color rgb=\"FFBFBFBF\"/></top>"
         + "<bottom style=\"thin\"><color rgb=\"FFBFBFBF\"/></bottom><diagonal/></border>"
         + "</borders>"
         + "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>"
         + "<cellXfs count=\"6\">"
         + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>"
         + "<xf numFmtId=\"0\" fontId=\"1\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyFont=\"1\" applyAlignment=\"1\"><alignment vertical=\"center\"/></xf>"
         + "<xf numFmtId=\"0\" fontId=\"3\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyFont=\"1\" applyAlignment=\"1\"><alignment vertical=\"center\" wrapText=\"1\"/></xf>"
         + "<xf numFmtId=\"0\" fontId=\"2\" fillId=\"2\" borderId=\"1\" xfId=\"0\" applyFont=\"1\" applyFill=\"1\" applyBorder=\"1\" applyAlignment=\"1\"><alignment horizontal=\"center\" vertical=\"center\" wrapText=\"1\"/></xf>"
         + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"1\" xfId=\"0\" applyBorder=\"1\" applyAlignment=\"1\"><alignment vertical=\"top\" wrapText=\"1\"/></xf>"
         + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"3\" borderId=\"1\" xfId=\"0\" applyFill=\"1\" applyBorder=\"1\" applyAlignment=\"1\"><alignment vertical=\"top\" wrapText=\"1\"/></xf>"
         + "</cellXfs>"
         + "<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles>"
         + "<dxfs count=\"0\"/>"
         + "<tableStyles count=\"0\" defaultTableStyle=\"TableStyleMedium2\" defaultPivotStyle=\"PivotStyleLight16\"/>"
         + "</styleSheet>";
      return xml.getBytes(StandardCharsets.UTF_8);
   }

   private static byte[] sheetXml(Sheet sheet) {
      int maxColumns = sheet.columnWidths().size();
      for (Row row : sheet.rows()) {
         maxColumns = Math.max(maxColumns, row.cells().size());
      }
      maxColumns = Math.max(1, maxColumns);
      int lastRow = Math.max(1, sheet.rows().size());

      StringBuilder xml = new StringBuilder(header());
      xml.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">")
         .append("<dimension ref=\"A1:").append(columnName(maxColumns)).append(lastRow).append("\"/>");
      if (sheet.frozenRows() > 0) {
         xml.append("<sheetViews><sheetView workbookViewId=\"0\">")
            .append("<pane ySplit=\"").append(sheet.frozenRows())
            .append("\" topLeftCell=\"A").append(sheet.frozenRows() + 1)
            .append("\" activePane=\"bottomLeft\" state=\"frozen\"/>")
            .append("<selection pane=\"bottomLeft\" activeCell=\"A")
            .append(sheet.frozenRows() + 1).append("\" sqref=\"A")
            .append(sheet.frozenRows() + 1).append("\"/>")
            .append("</sheetView></sheetViews>");
      } else {
         xml.append("<sheetViews><sheetView workbookViewId=\"0\"/></sheetViews>");
      }
      xml.append("<sheetFormatPr defaultRowHeight=\"15\"/>");
      if (!sheet.columnWidths().isEmpty()) {
         xml.append("<cols>");
         for (int index = 0; index < sheet.columnWidths().size(); index++) {
            xml.append("<col min=\"").append(index + 1).append("\" max=\"")
               .append(index + 1).append("\" width=\"")
               .append(sheet.columnWidths().get(index))
               .append("\" customWidth=\"1\"/>");
         }
         xml.append("</cols>");
      }
      xml.append("<sheetData>");
      for (int rowIndex = 1; rowIndex <= sheet.rows().size(); rowIndex++) {
         Row row = sheet.rows().get(rowIndex - 1);
         xml.append("<row r=\"").append(rowIndex).append("\"");
         if (rowIndex <= sheet.frozenRows()) {
            xml.append(" customHeight=\"1\" ht=\"").append(rowIndex == 1 ? 24 : 18).append("\"");
         }
         if (row.cells().isEmpty()) {
            xml.append("/>");
            continue;
         }
         xml.append(">");
         for (int columnIndex = 1; columnIndex <= row.cells().size(); columnIndex++) {
            Cell cell = row.cells().get(columnIndex - 1);
            String reference = columnName(columnIndex) + rowIndex;
            if (cell.text().isEmpty()) {
               xml.append("<c r=\"").append(reference).append("\" s=\"").append(cell.style())
                  .append("\"/>");
            } else {
               xml.append("<c r=\"").append(reference).append("\" s=\"").append(cell.style())
                  .append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                  .append(xml(cell.text())).append("</t></is></c>");
            }
         }
         xml.append("</row>");
      }
      xml.append("</sheetData>");
      if (sheet.autoFilter() != null && !sheet.autoFilter().isBlank()) {
         xml.append("<autoFilter ref=\"").append(xml(sheet.autoFilter())).append("\"/>");
      }
      if (!sheet.dataValidations().isEmpty()) {
         xml.append("<dataValidations count=\"").append(sheet.dataValidations().size())
            .append("\">");
         for (Validation validation : sheet.dataValidations()) {
            xml.append("<dataValidation type=\"list\" allowBlank=\"1\" showInputMessage=\"1\" showErrorMessage=\"1\" sqref=\"")
               .append(xml(validation.sqref())).append("\"><formula1>")
               .append(xml(validation.formula1())).append("</formula1></dataValidation>");
         }
         xml.append("</dataValidations>");
      }
      return xml.append("</worksheet>").toString().getBytes(StandardCharsets.UTF_8);
   }

   // ---- safety helpers ----

   private static boolean isOleContainer(byte[] bytes) {
      byte[] signature = new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0,
         (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1};
      if (bytes.length < signature.length) {
         return false;
      }
      for (int index = 0; index < signature.length; index++) {
         if (bytes[index] != signature[index]) {
            return false;
         }
      }
      return true;
   }

   /**
    * Reject any path spelling that could alias a dangerous part after normalization. Every segment
    * must be a real name: {@code .}, {@code ..}, empty and repeated separators are all refused.
    */
   private static String validateEntryName(String name) {
      if (name == null || name.isBlank()) {
         throw new IllegalArgumentException("workbook has a blank ZIP entry name");
      }
      if (name.indexOf('\\') >= 0 || name.startsWith("/")) {
         throw new IllegalArgumentException("workbook has an unsafe ZIP entry name: " + name);
      }
      String[] segments = name.split("/", -1);
      for (String segment : segments) {
         if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
            throw new IllegalArgumentException(
               "workbook ZIP entry has an unsafe normalized segment: " + name);
         }
      }
      return name;
   }

   private static boolean isContentTypes(String name) {
      return "[Content_Types].xml".equals(name);
   }

   private static boolean isDangerousPart(String name) {
      String lower = name.toLowerCase(Locale.ROOT);
      return lower.endsWith("vbaproject.bin")
         || lower.startsWith("xl/externallinks/")
         || lower.startsWith("xl/embeddings/")
         || lower.startsWith("xl/activex/")
         || lower.startsWith("xl/ctrlprops/")
         || lower.startsWith("xl/oleobjects/")
         || lower.startsWith("xl/querytables/")
         || lower.startsWith("xl/connections.xml")
         || lower.startsWith("customui/")
         || lower.startsWith("xl/customui/")
         || lower.endsWith(".exe") || lower.endsWith(".dll")
         || lower.endsWith(".js") || lower.endsWith(".vbs") || lower.endsWith(".wsf");
   }

   private static void validateFileName(String fileName) {
      if (fileName == null || fileName.isBlank()) {
         throw new IllegalArgumentException("file name must not be blank");
      }
      if (fileName.indexOf('/') >= 0 || fileName.indexOf('\\') >= 0
            || fileName.contains("..") || fileName.startsWith(".")) {
         throw new IllegalArgumentException("unsafe file name: " + fileName);
      }
      if (!fileName.toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
         throw new IllegalArgumentException("workbook file name must end with .xlsx: " + fileName);
      }
   }

   private static void requireWorkbookSize(byte[] bytes, ArtifactLimits limits) {
      Objects.requireNonNull(bytes, "bytes");
      Objects.requireNonNull(limits, "limits");
      if (bytes.length > limits.maxWorkbookBytes()) {
         throw new IllegalArgumentException("workbook exceeds the configured size limit: "
            + bytes.length + " > " + limits.maxWorkbookBytes());
      }
   }

   private static Path deduplicatedName(Path requested, int attempt) {
      String fileName = requested.getFileName().toString();
      int dot = fileName.lastIndexOf('.');
      String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
      String extension = dot > 0 ? fileName.substring(dot) : "";
      return requested.resolveSibling(stem + "-" + attempt + extension);
   }

   private static void put(ZipOutputStream zip, String name, byte[] content) throws IOException {
      ZipEntry entry = new ZipEntry(name);
      entry.setTimeLocal(ZIP_TIME);
      zip.putNextEntry(entry);
      zip.write(content);
      zip.closeEntry();
   }

   private static String header() {
      return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>";
   }

   private static String columnName(int index) {
      StringBuilder name = new StringBuilder();
      int value = index;
      while (value > 0) {
         int remainder = (value - 1) % 26;
         name.insert(0, (char) ('A' + remainder));
         value = (value - 1) / 26;
      }
      return name.toString();
   }

   /** XML-escape text and drop code points that XML 1.0 cannot represent. */
   static String xml(String text) {
      if (text == null) {
         return "";
      }
      StringBuilder out = new StringBuilder(text.length() + 16);
      for (int offset = 0; offset < text.length(); ) {
         int codePoint = text.codePointAt(offset);
         offset += Character.charCount(codePoint);
         if (!validXmlCodePoint(codePoint)) {
            continue;
         }
         switch (codePoint) {
            case '&' -> out.append("&amp;");
            case '<' -> out.append("&lt;");
            case '>' -> out.append("&gt;");
            case '"' -> out.append("&quot;");
            case '\'' -> out.append("&apos;");
            default -> out.appendCodePoint(codePoint);
         }
      }
      return out.toString();
   }

   private static boolean validXmlCodePoint(int codePoint) {
      return codePoint == 0x9 || codePoint == 0xA || codePoint == 0xD
         || (codePoint >= 0x20 && codePoint <= 0xD7FF)
         || (codePoint >= 0xE000 && codePoint <= 0xFFFD)
         || (codePoint >= 0x10000 && codePoint <= 0x10FFFF);
   }
}
