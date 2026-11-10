package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.testflow.clarification.ResolutionBatch;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.dhatim.fastexcel.reader.Cell;
import org.dhatim.fastexcel.reader.CellType;
import org.dhatim.fastexcel.reader.ExcelReaderException;
import org.dhatim.fastexcel.reader.ReadableWorkbook;
import org.dhatim.fastexcel.reader.ReadingOptions;

/**
 * Reads a filled product clarification workbook through the existing fastexcel-reader dependency.
 *
 * <p>Only the exact two-sheet contract, the exact eight-column header at row 4 and continuous
 * {@code Q001...} IDs are accepted. The workbook is treated as untrusted data: the ZIP container is
 * checked first (size, entry count, expansion ratio, macros and external links), and formulas are
 * never evaluated. A formula cell in the answer column is preserved as its literal formula text,
 * which stays inert data and does not become a confirmation.</p>
 */
public final class ClarificationXlsxImporter {

   private static final int HEADER_ROW = 4;
   private static final int ANSWER_COLUMN = 6;
   private static final int NOTE_COLUMN = 7;

   private final ArtifactLimits limits;

   public ClarificationXlsxImporter() {
      this(ArtifactLimits.defaults());
   }

   public ClarificationXlsxImporter(ArtifactLimits limits) {
      this.limits = Objects.requireNonNull(limits, "limits");
   }

   public ResolutionBatch read(Path file) {
      Objects.requireNonNull(file, "file");
      byte[] bytes = XlsxSupport.readValidated(file, limits);
      try (ReadableWorkbook workbook = new ReadableWorkbook(
            new ByteArrayInputStream(bytes), new ReadingOptions(false, false))) {
         List<org.dhatim.fastexcel.reader.Sheet> sheets = workbook.getSheets().toList();
         requireSheets(sheets);
         Map<Integer, org.dhatim.fastexcel.reader.Row> rows =
            readRows(sheets.get(0));
         requireHeader(rows.get(HEADER_ROW));
         return readAnswers(rows);
      } catch (IOException | ExcelReaderException e) {
         throw new IllegalArgumentException("not a readable .xlsx workbook: " + e.getMessage(), e);
      }
   }

   private static void requireSheets(List<org.dhatim.fastexcel.reader.Sheet> sheets) {
      List<String> names = new ArrayList<>();
      for (org.dhatim.fastexcel.reader.Sheet sheet : sheets) {
         names.add(sheet.getName());
      }
      if (!names.equals(List.of(ClarificationXlsxExporter.QUESTION_SHEET,
            ClarificationXlsxExporter.SUMMARY_SHEET))) {
         throw new IllegalArgumentException(
            "workbook must contain exactly two sheets in order: "
               + ClarificationXlsxExporter.QUESTION_SHEET + " and "
               + ClarificationXlsxExporter.SUMMARY_SHEET + " but found " + names);
      }
   }

   private static Map<Integer, org.dhatim.fastexcel.reader.Row> readRows(
      org.dhatim.fastexcel.reader.Sheet sheet) throws IOException {
      Map<Integer, org.dhatim.fastexcel.reader.Row> rows = new TreeMap<>();
      for (org.dhatim.fastexcel.reader.Row row : sheet.read()) {
         rows.put(row.getRowNum(), row);
      }
      return rows;
   }

   private static void requireHeader(org.dhatim.fastexcel.reader.Row header) {
      if (header == null) {
         throw new IllegalArgumentException(
            "产品核对问题表 is missing the header row at row " + HEADER_ROW);
      }
      for (int column = 0; column < ClarificationXlsxExporter.QUESTION_COLUMNS.size(); column++) {
         String expected = ClarificationXlsxExporter.QUESTION_COLUMNS.get(column);
         String actual = literalText(cell(header, column));
         if (!expected.equals(actual)) {
            throw new IllegalArgumentException(
               "产品核对问题表 header mismatch at column " + (column + 1)
                  + ": expected '" + expected + "' but found '" + actual + "'");
         }
      }
      for (int column = ClarificationXlsxExporter.QUESTION_COLUMNS.size();
           column < header.getCellCount(); column++) {
         if (!literalText(cell(header, column)).isBlank()) {
            throw new IllegalArgumentException(
               "产品核对问题表 has an unexpected extra column at index " + (column + 1));
         }
      }
   }

   private static ResolutionBatch readAnswers(
      Map<Integer, org.dhatim.fastexcel.reader.Row> rows) {
      List<ResolutionBatch.Answer> answers = new ArrayList<>();
      int expectedNumber = 1;
      for (Map.Entry<Integer, org.dhatim.fastexcel.reader.Row> entry : rows.entrySet()) {
         int rowNumber = entry.getKey();
         if (rowNumber <= HEADER_ROW) {
            continue;
         }
         org.dhatim.fastexcel.reader.Row row = entry.getValue();
         String id = literalText(cell(row, 0));
         if (id.isBlank()) {
            if (hasContent(row)) {
               throw new IllegalArgumentException(
                  "产品核对问题表 row " + rowNumber
                     + " has content but no question ID");
            }
            continue;
         }
         String expectedId = String.format(java.util.Locale.ROOT, "Q%03d", expectedNumber);
         if (!id.matches("Q\\d{3}")) {
            throw new IllegalArgumentException(
               "产品核对问题表 question ID must match Q\\d{3}: " + id);
         }
         if (!expectedId.equals(id)) {
            throw new IllegalArgumentException(
               "产品核对问题表 question IDs must be continuous and ordered: expected "
                  + expectedId + " but found " + id + " at row " + rowNumber);
         }
         expectedNumber++;
         for (int column = ClarificationXlsxExporter.QUESTION_COLUMNS.size();
              column < row.getCellCount(); column++) {
            if (!literalText(cell(row, column)).isBlank()) {
               throw new IllegalArgumentException(
                  "产品核对问题表 row " + rowNumber
                     + " has an unexpected extra column at index " + (column + 1));
            }
         }
         String answer = literalText(cell(row, ANSWER_COLUMN));
         String note = literalText(cell(row, NOTE_COLUMN));
         if (!answer.isBlank()) {
            answers.add(new ResolutionBatch.Answer(id, answer, note));
         } else if (!note.isBlank()) {
            throw new IllegalArgumentException(
               "产品核对问题表 row " + rowNumber
                  + " has a note but no product answer; a note alone is not an answer");
         }
      }
      return new ResolutionBatch(answers);
   }

   private static boolean hasContent(org.dhatim.fastexcel.reader.Row row) {
      for (int column = 0; column < row.getCellCount(); column++) {
         if (!literalText(cell(row, column)).isBlank()) {
            return true;
         }
      }
      return false;
   }

   private static Cell cell(org.dhatim.fastexcel.reader.Row row, int column) {
      return row.getOptionalCell(column).orElse(null);
   }

   /**
    * Literal cell data. A formula cell is returned as formula text, never as its cached/evaluated
    * value; no formula engine is invoked.
    */
   private static String literalText(Cell cell) {
      if (cell == null) {
         return "";
      }
      if (cell.getType() == CellType.FORMULA) {
         String formula = cell.getFormula();
         if (formula != null && !formula.isEmpty()) {
            return formula.startsWith("=") ? formula : "=" + formula;
         }
      }
      return cell.getText();
   }
}
