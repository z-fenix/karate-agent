package io.karatelabs.ext.testflow.export;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Independent black-box assertions over a real XLSX package (JDK ZIP and secure DOM/XML).
 *
 * <p>These helpers deliberately do not call the exporter's in-memory model: every assertion reads
 * the actual parts written to the ZIP. That keeps a green test from merely confirming that the
 * writer agrees with itself.</p>
 */
public final class XlsxAssert {

   private XlsxAssert() {
   }

   public static void sheetNames(Path file, String... expected) {
      assertEquals(List.of(expected), sheetNames(file));
   }

   public static List<String> sheetNames(Path file) {
      Map<String, byte[]> entries = entries(file);
      Document workbook = parse(entries.get("xl/workbook.xml"));
      List<String> names = new ArrayList<>();
      for (Element sheet : elements(workbook, "sheet")) {
         names.add(sheet.getAttribute("name"));
      }
      return List.copyOf(names);
   }

   public static List<String> headerRow(Path file, String sheetName, int rowNumber) {
      return rowValues(file, sheetName, rowNumber);
   }

   public static void assertHeaderRow(Path file, String sheetName, int rowNumber,
                                      String... expected) {
      assertEquals(List.of(expected), headerRow(file, sheetName, rowNumber));
   }

   public static void noDataValidationWithRange(Path file, String... forbiddenRanges) {
      for (String sqref : dataValidationRanges(file, "产品核对问题表")) {
         for (String forbidden : forbiddenRanges) {
            assertTrue("data validation " + sqref + " must not contain " + forbidden,
               !sqref.contains(forbidden));
         }
      }
   }

   public static List<String> dataValidationRanges(Path file, String sheetName) {
      List<String> ranges = new ArrayList<>();
      for (Element validation : elements(sheetDocument(file, sheetName), "dataValidation")) {
         ranges.add(validation.getAttribute("sqref"));
      }
      return List.copyOf(ranges);
   }

   public static int frozenRows(Path file, String sheetName) {
      for (Element pane : elements(sheetDocument(file, sheetName), "pane")) {
         if ("frozen".equals(pane.getAttribute("state"))) {
            String split = pane.getAttribute("ySplit");
            return split.isEmpty() ? 0 : Integer.parseInt(split);
         }
      }
      return 0;
   }

   public static String autoFilter(Path file, String sheetName) {
      List<Element> filters = elements(sheetDocument(file, sheetName), "autoFilter");
      return filters.isEmpty() ? "" : filters.get(0).getAttribute("ref");
   }

   public static String cellText(Path file, String sheetName, int row, int column) {
      Cell value = cell(file, sheetName, row, column);
      return value == null ? "" : value.text();
   }

   public static String cellType(Path file, String sheetName, int row, int column) {
      Cell value = cell(file, sheetName, row, column);
      return value == null ? null : value.type();
   }

   public static boolean cellHasFormula(Path file, String sheetName, int row, int column) {
      Cell value = cell(file, sheetName, row, column);
      return value != null && value.formula();
   }

   public static String rawSheetXml(Path file, String sheetName) {
      return new String(entries(file).get(sheetPart(file, sheetName)), StandardCharsets.UTF_8);
   }

   /** Uniform ARGB fill across every populated cell in a row, or null when absent/mixed. */
   public static String rowFill(Path file, String sheetName, int row) {
      Map<String, byte[]> entries = entries(file);
      Document styles = parse(entries.get(stylesPart(entries)));
      List<String> fills = new ArrayList<>();
      for (Element fill : elements(styles, "fill")) {
         String color = null;
         for (Element pattern : elements(fill, "patternFill")) {
            String type = pattern.getAttribute("patternType");
            if ("solid".equals(type)) {
               for (Element fg : elements(pattern, "fgColor")) {
                  color = fg.getAttribute("rgb");
               }
            }
         }
         fills.add(color);
      }
      List<Element> xfs = elements(styles, "cellXfs");
      List<Element> xfList = xfs.isEmpty() ? List.of() : elements(xfs.get(0), "xf");
      Set<String> rowFills = new LinkedHashSet<>();
      for (Cell cell : rowCells(file, sheetName, row).values()) {
         String fill = null;
         if (cell.style() != null) {
            int style = Integer.parseInt(cell.style());
            if (style >= 0 && style < xfList.size()) {
               String fillId = xfList.get(style).getAttribute("fillId");
               if (!fillId.isEmpty()) {
                  int index = Integer.parseInt(fillId);
                  if (index >= 0 && index < fills.size()) {
                     fill = fills.get(index);
                  }
               }
            }
         }
         rowFills.add(fill);
      }
      return rowFills.size() == 1 ? rowFills.iterator().next() : null;
   }

   /** True when every populated cell in the row requests wrapped text. */
   public static boolean rowWraps(Path file, String sheetName, int row) {
      Map<String, byte[]> entries = entries(file);
      Document styles = parse(entries.get(stylesPart(entries)));
      List<Element> xfs = elements(styles, "cellXfs");
      List<Element> xfList = xfs.isEmpty() ? List.of() : elements(xfs.get(0), "xf");
      Map<Integer, Cell> cells = rowCells(file, sheetName, row);
      if (cells.isEmpty()) {
         return false;
      }
      for (Cell cell : cells.values()) {
         boolean wrapped = false;
         if (cell.style() != null) {
            int style = Integer.parseInt(cell.style());
            if (style >= 0 && style < xfList.size()) {
               for (Element alignment : elements(xfList.get(style), "alignment")) {
                  wrapped = "1".equals(alignment.getAttribute("wrapText"))
                     || "true".equalsIgnoreCase(alignment.getAttribute("wrapText"));
               }
            }
         }
         if (!wrapped) {
            return false;
         }
      }
      return true;
   }

   /** Count data rows after the four-row heading block that contain any non-blank value. */
   public static int dataRowCount(Path file, String sheetName) {
      int count = 0;
      for (int row = 5; ; row++) {
         Map<Integer, Cell> cells = rowCells(file, sheetName, row);
         if (cells.isEmpty()) {
            return count;
         }
         boolean nonBlank = false;
         for (Cell cell : cells.values()) {
            nonBlank |= !cell.text().isBlank();
         }
         if (nonBlank) {
            count++;
         }
      }
   }

   public static List<String> columnValues(Path file, String sheetName, int column,
                                           int startRow) {
      List<String> values = new ArrayList<>();
      for (int row = startRow; ; row++) {
         Cell cell = cell(file, sheetName, row, column);
         if (cell == null || (cell.text().isBlank() && row > startRow + 500)) {
            break;
         }
         if (cell.text().isBlank() && values.isEmpty() && row > startRow) {
            break;
         }
         if (!cell.text().isBlank()) {
            values.add(cell.text());
         }
      }
      return List.copyOf(values);
   }

   public static List<String> ids(Path file, String sheetName) {
      List<String> ids = new ArrayList<>();
      for (int row = 5; ; row++) {
         Cell cell = cell(file, sheetName, row, 1);
         if (cell == null || cell.text().isBlank()) {
            break;
         }
         ids.add(cell.text());
      }
      return List.copyOf(ids);
   }

   public static void continuousIds(Path file, String sheetName, String prefix) {
      List<String> ids = ids(file, sheetName);
      for (int index = 0; index < ids.size(); index++) {
         String expected = prefix + String.format(java.util.Locale.ROOT, "%03d", index + 1);
         assertEquals("case IDs must stay continuous in " + sheetName,
            expected, ids.get(index));
      }
   }

   public static List<String> entryNames(Path file) {
      try (ZipFile zip = new ZipFile(file.toFile())) {
         List<String> names = new ArrayList<>();
         zip.stream().forEach(entry -> names.add(entry.getName()));
         return List.copyOf(names);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public static void assertValidZip(Path file) {
      try (ZipFile zip = new ZipFile(file.toFile())) {
         zip.stream().forEach(entry -> {
            try (var stream = zip.getInputStream(entry)) {
               stream.transferTo(java.io.OutputStream.nullOutputStream());
            } catch (IOException e) {
               throw new UncheckedIOException(e);
            }
         });
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public static byte[] bytes(Path file) {
      try {
         return Files.readAllBytes(file);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public static void assertCell(Path file, String sheetName, int row, int column,
                                 String expected) {
      assertEquals(expected, cellText(file, sheetName, row, column));
   }

   public static void assertNoFormula(Path file, String sheetName) {
      String xml = rawSheetXml(file, sheetName);
      assertTrue("sheet must not contain formula elements: " + sheetName,
         !xml.contains("<f>") && !xml.contains("<f "));
   }

   public static void assertRowHighlighted(Path file, String sheetName, int row) {
      assertNotNull("row " + row + " must be highlighted", rowFill(file, sheetName, row));
   }

   public static void assertRowNotHighlighted(Path file, String sheetName, int row) {
      assertNull("row " + row + " must not be highlighted", rowFill(file, sheetName, row));
   }

   // ---- internals ----

   private static Map<String, byte[]> entries(Path file) {
      try (ZipFile zip = new ZipFile(file.toFile())) {
         Map<String, byte[]> entries = new LinkedHashMap<>();
         zip.stream().forEach(entry -> {
            try (var stream = zip.getInputStream(entry)) {
               entries.put(entry.getName(), stream.readAllBytes());
            } catch (IOException e) {
               throw new UncheckedIOException(e);
            }
         });
         return entries;
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static Document sheetDocument(Path file, String sheetName) {
      return parse(entries(file).get(sheetPart(file, sheetName)));
   }

   private static String sheetPart(Path file, String sheetName) {
      Map<String, byte[]> entries = entries(file);
      String workbookPart = "xl/workbook.xml";
      Document workbook = parse(entries.get(workbookPart));
      String relationshipId = null;
      for (Element sheet : elements(workbook, "sheet")) {
         if (sheetName.equals(sheet.getAttribute("name"))) {
            relationshipId = sheet.getAttributeNS(
               "http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id");
            if (relationshipId == null || relationshipId.isEmpty()) {
               relationshipId = sheet.getAttribute("r:id");
            }
            break;
         }
      }
      assertNotNull("sheet not found: " + sheetName, relationshipId);
      String relsPart = "xl/_rels/workbook.xml.rels";
      Document rels = parse(entries.get(relsPart));
      for (Element relationship : elements(rels, "Relationship")) {
         if (relationshipId.equals(relationship.getAttribute("Id"))) {
            return resolve("xl/", relationship.getAttribute("Target"));
         }
      }
      throw new AssertionError("no workbook relationship for " + relationshipId);
   }

   private static String stylesPart(Map<String, byte[]> entries) {
      String relsPart = "xl/_rels/workbook.xml.rels";
      if (entries.containsKey(relsPart)) {
         Document rels = parse(entries.get(relsPart));
         for (Element relationship : elements(rels, "Relationship")) {
            if (relationship.getAttribute("Type").endsWith("/styles")) {
               return resolve("xl/", relationship.getAttribute("Target"));
            }
         }
      }
      return "xl/styles.xml";
   }

   private static String resolve(String base, String target) {
      if (target.startsWith("/")) {
         return target.substring(1);
      }
      return Path.of(base, target).normalize().toString().replace('\\', '/');
   }

   private static List<String> rowValues(Path file, String sheetName, int row) {
      Map<Integer, Cell> cells = rowCells(file, sheetName, row);
      if (cells.isEmpty()) {
         return List.of();
      }
      int max = cells.keySet().stream().mapToInt(Integer::intValue).max().orElse(0);
      List<String> values = new ArrayList<>();
      for (int column = 1; column <= max; column++) {
         Cell value = cells.get(column);
         values.add(value == null ? "" : value.text());
      }
      return List.copyOf(values);
   }

   private static Cell cell(Path file, String sheetName, int row, int column) {
      return rowCells(file, sheetName, row).get(column);
   }

   private static Map<Integer, Cell> rowCells(Path file, String sheetName, int row) {
      Document document = sheetDocument(file, sheetName);
      Map<Integer, Cell> cells = new TreeMap<>();
      for (Element rowElement : elements(document, "row")) {
         if (!String.valueOf(row).equals(rowElement.getAttribute("r"))) {
            continue;
         }
         for (Element cell : elements(rowElement, "c")) {
            int column = columnIndex(cell.getAttribute("r"));
            boolean formula = !elements(cell, "f").isEmpty();
            StringBuilder text = new StringBuilder();
            for (Element inline : elements(cell, "is")) {
               for (Element value : elements(inline, "t")) {
                  text.append(value.getTextContent());
               }
            }
            if (text.isEmpty()) {
               for (Element value : elements(cell, "v")) {
                  text.append(value.getTextContent());
               }
            }
            cells.put(column, new Cell(text.toString(),
               cell.hasAttribute("t") ? cell.getAttribute("t") : "n",
               cell.hasAttribute("s") ? cell.getAttribute("s") : null,
               formula));
         }
      }
      return cells;
   }

   private static int columnIndex(String reference) {
      int column = 0;
      for (int index = 0; index < reference.length(); index++) {
         char ch = reference.charAt(index);
         if (Character.isLetter(ch)) {
            column = column * 26 + (Character.toUpperCase(ch) - 'A' + 1);
         } else {
            break;
         }
      }
      return column;
   }

   private static Document parse(byte[] xml) {
      if (xml == null) {
         throw new AssertionError("missing workbook part");
      }
      try {
         DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
         factory.setNamespaceAware(true);
         factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
         factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
         factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
         factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
         factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
         factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
         return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
      } catch (ParserConfigurationException | SAXException | IOException e) {
         throw new AssertionError("cannot parse workbook XML", e);
      }
   }

   private static List<Element> elements(Document document, String localName) {
      NodeList nodes = document.getElementsByTagNameNS("*", localName);
      List<Element> elements = new ArrayList<>();
      for (int index = 0; index < nodes.getLength(); index++) {
         Node node = nodes.item(index);
         if (node instanceof Element element) {
            elements.add(element);
         }
      }
      return elements;
   }

   private static List<Element> elements(Element parent, String localName) {
      NodeList nodes = parent.getElementsByTagNameNS("*", localName);
      List<Element> elements = new ArrayList<>();
      for (int index = 0; index < nodes.getLength(); index++) {
         Node node = nodes.item(index);
         if (node instanceof Element element) {
            elements.add(element);
         }
      }
      return elements;
   }

   private record Cell(String text, String type, String style, boolean formula) {
   }
}
