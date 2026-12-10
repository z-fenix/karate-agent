package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.design.GroupedCases;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import tools.jackson.databind.json.JsonMapper;

/**
 * Deterministic XMind, FreeMind and offline mind-map HTML views over the same canonical
 * {@link GroupedCases} hierarchy used by {@link XmindOutlineExporter}.
 *
 * <p>The {@code .xmind} file is a deterministic ZIP (fixed timestamp, fixed entry order) containing
 * CRC-correct {@code content.json}, {@code metadata.json} and {@code manifest.json}. Node IDs are
 * derived from stable hierarchy paths, never random UUIDs. The FreeMind file is well-formed escaped
 * XML. The HTML file is fully self-contained: no script, style, image or other resource is loaded
 * from a remote origin, and all case text is escaped so untrusted content cannot inject markup or
 * script.</p>
 */
public final class MindMapExporter {

   static final String XMIND_FILE = "mindmap.xmind";
   static final String FREEMIND_FILE = "mindmap.mm";
   static final String HTML_FILE = "mindmap.html";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final LocalDateTime ZIP_TIME = LocalDateTime.of(1980, 1, 1, 0, 0, 0);
   private static final String CREATOR_NAME = "Karate TestFlow";
   private static final String CREATOR_VERSION = "1.0";

   private final ArtifactLimits limits;
   private final ExportRedactor redaction;

   public MindMapExporter() {
      this(ArtifactLimits.defaults());
   }

   public MindMapExporter(ArtifactLimits limits) {
      this(limits, java.util.function.UnaryOperator.identity());
   }

   public MindMapExporter(ArtifactLimits limits, java.util.function.UnaryOperator<String> redactor) {
      this.limits = Objects.requireNonNull(limits, "limits");
      this.redaction = new ExportRedactor(redactor);
   }

   /** Write all three views to a directory, or only an explicitly named .xmind/.mm/.html file. */
   public List<ArtifactRef> write(GroupedCases groupedCases, Path target) {
      return write(groupedCases, target, Map.of());
   }

   /**
    * Write the same views with formal-result/Bug sidecar overlays for {@code actual_result},
    * {@code bug_id} and {@code owner}. Only an explicit overlay map supplied from saved formal
    * result/Bug sidecars may change those fields; authoring or browser display state never does.
    */
   public List<ArtifactRef> write(GroupedCases groupedCases, Path target,
                                  Map<String, Overlay> overlays) {
      return write(groupedCases, target, overlays, List.of());
   }

   public List<ArtifactRef> write(GroupedCases groupedCases, Path target,
      Map<String, Overlay> overlays, List<ExportManifest.SourceSnapshot> attachments) {
      if (attachments.size() > limits.maxAttachments()) throw new IllegalArgumentException("mind-map attachment count limit");
      Objects.requireNonNull(groupedCases, "groupedCases");
      Objects.requireNonNull(target, "target");
      XmindOutlineExporter.Outline outline = withOverlays(
         XmindOutlineExporter.outlineOf(groupedCases), overlays == null ? Map.of() : overlays);
      outline = redaction.presentation(outline, XmindOutlineExporter.Outline.class);

      if (XmindOutlineExporter.isDirectoryTarget(target)) {
         byte[] xmind = xmind(outline, attachments);
         byte[] freeMind = freeMind(outline);
         byte[] html = html(outline);
         return XmindOutlineExporter.publishDirectory(target, List.of(
            new XmindOutlineExporter.PlannedArtifact(XMIND_FILE, xmind),
            new XmindOutlineExporter.PlannedArtifact(FREEMIND_FILE, freeMind),
            new XmindOutlineExporter.PlannedArtifact(HTML_FILE, html)), limits);
      }

      Path absolute = target.toAbsolutePath().normalize();
      String fileName = absolute.getFileName().toString();
      String lower = fileName.toLowerCase(Locale.ROOT);
      byte[] bytes;
      if (lower.endsWith(".xmind")) {
         bytes = xmind(outline, attachments);
      } else if (lower.endsWith(".mm")) {
         bytes = freeMind(outline);
      } else if (lower.endsWith(".html")) {
         bytes = html(outline);
      } else {
         throw new IllegalArgumentException(
            "mind-map target must be a directory or a .xmind/.mm/.html file: " + target);
      }
      return List.of(XmindOutlineExporter.writeAtomic(absolute, bytes, limits));
   }

   private static XmindOutlineExporter.Outline withOverlays(
      XmindOutlineExporter.Outline outline, Map<String, Overlay> overlays) {
      if (overlays.isEmpty()) {
         return outline;
      }
      List<XmindOutlineExporter.ModuleNode> modules = new ArrayList<>();
      for (XmindOutlineExporter.ModuleNode module : outline.modules()) {
         List<XmindOutlineExporter.GroupNode> groups = new ArrayList<>();
         for (XmindOutlineExporter.GroupNode group : module.groups()) {
            List<XmindOutlineExporter.CaseNode> cases = new ArrayList<>();
            for (XmindOutlineExporter.CaseNode value : group.cases()) {
               Overlay overlay = overlays.get(value.value().caseId());
               if (overlay == null) {
                  cases.add(value);
                  continue;
               }
               List<XmindOutlineExporter.Detail> details = new ArrayList<>(value.details());
               add(details, "实际结果", overlay.actualResult());
               add(details, "Bug", overlay.bugId());
               add(details, "负责人", overlay.owner());
               cases.add(new XmindOutlineExporter.CaseNode(value.value(), value.heading(),
                  List.copyOf(details)));
            }
            groups.add(new XmindOutlineExporter.GroupNode(group.title(), List.copyOf(cases)));
         }
         modules.add(new XmindOutlineExporter.ModuleNode(module.title(), List.copyOf(groups)));
      }
      return new XmindOutlineExporter.Outline(outline.rootTitle(), List.copyOf(modules));
   }

   private static void add(List<XmindOutlineExporter.Detail> details, String label,
                           String value) {
      if (value != null && !value.isBlank()) {
         details.add(new XmindOutlineExporter.Detail(label, value));
      }
   }

   /**
    * Formal-result/Bug sidecar overlay. An empty value is omitted rather than inferred from source
    * text, authoring state or a browser display projection.
    */
   public record Overlay(String actualResult, String bugId, String owner) {
      public Overlay {
         actualResult = actualResult == null ? "" : actualResult;
         bugId = bugId == null ? "" : bugId;
         owner = owner == null ? "" : owner;
      }
   }

   // ---- .xmind ----

   private byte[] xmind(XmindOutlineExporter.Outline outline, List<ExportManifest.SourceSnapshot> attachments) {
      String sheetId = stableId("sheet", outline.rootTitle());
      Map<String, Object> root = rootTopic(outline);
      Map<String, Object> sheet = new LinkedHashMap<>();
      sheet.put("id", sheetId);
      sheet.put("class", "sheet");
      sheet.put("title", outline.rootTitle());
      sheet.put("rootTopic", root);
      sheet.put("topicPositioning", "fixed");

      String content = json(List.of(sheet));

      Map<String, Object> creator = new LinkedHashMap<>();
      creator.put("name", CREATOR_NAME);
      creator.put("version", CREATOR_VERSION);
      Map<String, Object> metadata = new LinkedHashMap<>();
      metadata.put("creator", creator);
      metadata.put("activeSheetId", sheetId);

      Map<String, Object> fileEntries = new LinkedHashMap<>();
      fileEntries.put("content.json", Map.of());
      fileEntries.put("metadata.json", Map.of());
      fileEntries.put("manifest.json", Map.of());
      Map<String, Object> manifest = new LinkedHashMap<>();
      manifest.put("file-entries", fileEntries);

      Map<String, byte[]> entries = new LinkedHashMap<>();
      entries.put("content.json", utf8(content));
      entries.put("metadata.json", utf8(json(metadata)));
      entries.put("content.xml", utf8("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
         + "<xmap-content xmlns=\"urn:xmind:xmap:xmlns:content:2.0\" version=\"2.0\"><sheet id=\""
         + sheetId + "\"><title>" + XmindOutlineExporter.xml(outline.rootTitle()) + "</title>"
         + xmlTopic(root) + "</sheet></xmap-content>"));
      fileEntries.put("content.xml", Map.of());
      long attachmentBytes = 0;
      List<Map<String,Object>> receipts = new ArrayList<>();
      for (int index=0;index<attachments.size();index++) {
         var source = attachments.get(index);
         attachmentBytes += source.artifact().size();
         if (attachmentBytes > limits.maxStageOutputBytes()) throw new IllegalArgumentException("mind-map attachment byte limit");
         byte[] bytes = io.karatelabs.ext.testflow.core.ArtifactIO.read(source.root(), Path.of(source.artifact().path()),
            limits.maxStageOutputBytes());
         if (bytes.length != source.artifact().size() || !Sha256.a(bytes).equals(source.artifact().sha256()))
            throw new IllegalStateException("mind-map source attachment changed");
         String text = new String(bytes, StandardCharsets.UTF_8);
         if (!redaction.text(text).equals(text))
            throw new IllegalArgumentException("source attachment contains secret material; supply a redacted source snapshot");
         String name = attachmentName(index, source);
         entries.put(name, bytes); fileEntries.put(name, Map.of());
         receipts.add(Map.of("entry", name, "source", source.artifact().path(), "sha256", source.artifact().sha256(), "size", bytes.length));
      }
      entries.put("attachments.json", utf8(json(receipts)));
      fileEntries.put("attachments.json", Map.of());
      entries.put("manifest.json", utf8(json(manifest)));
      byte[] archive = zip(entries);
      new SecureArchiveReader().readBytes(archive, limits);
      return archive;
   }

   public static String attachmentName(int index, ExportManifest.SourceSnapshot source) {
      return String.format(Locale.ROOT, "attachments/%03d-%s", index + 1,
         XlsxSupport.safeFileName(Path.of(source.artifact().path()).getFileName().toString(), "source"));
   }

   private static String xmlTopic(Map<String,Object> topic) {
      StringBuilder xml = new StringBuilder("<topic id=\"");
      xml.append(XmindOutlineExporter.xml(String.valueOf(topic.get("id")))).append("\"><title>")
         .append(XmindOutlineExporter.xml(String.valueOf(topic.get("title")))).append("</title>");
      if (topic.get("children") instanceof Map<?,?> children && children.get("attached") instanceof List<?> attached) {
         xml.append("<children><topics type=\"attached\">");
         for (Object child : attached) {
            @SuppressWarnings("unchecked") Map<String,Object> node = (Map<String,Object>) child;
            xml.append(xmlTopic(node));
         }
         xml.append("</topics></children>");
      }
      return xml.append("</topic>").toString();
   }

   private static Map<String, Object> rootTopic(XmindOutlineExporter.Outline outline) {
      Map<String, Integer> hierarchyOccurrences = new LinkedHashMap<>();
      Map<String, Integer> caseOccurrences = new LinkedHashMap<>();
      List<Map<String, Object>> modules = new ArrayList<>();
      for (XmindOutlineExporter.ModuleNode module : outline.modules()) {
         List<Map<String, Object>> groups = new ArrayList<>();
         for (XmindOutlineExporter.GroupNode group : module.groups()) {
            List<Map<String, Object>> cases = new ArrayList<>();
            for (XmindOutlineExporter.CaseNode value : group.cases()) {
               String caseId = value.value().caseId();
               int occurrence = caseOccurrences.merge(caseId, 1, Integer::sum);
               String casePath = "case:" + caseId + "#" + occurrence;
               List<Map<String, Object>> details = new ArrayList<>();
               for (int index = 0; index < value.details().size(); index++) {
                  XmindOutlineExporter.Detail detail = value.details().get(index);
                  details.add(topic(detail.text(), casePath + ":detail:" + index));
               }
               cases.add(topic(value.heading(), casePath, details));
            }
            String groupPath = "group:" + module.title() + "/" + group.title();
            groups.add(topic(group.title(), distinctPath(groupPath, hierarchyOccurrences), cases));
         }
         String modulePath = "module:" + module.title();
         modules.add(topic(module.title(), distinctPath(modulePath, hierarchyOccurrences), groups));
      }
      Map<String, Object> root = topic(outline.rootTitle(),
         "root:" + outline.rootTitle(), modules);
      root.put("structureClass", "org.xmind.ui.map.unbalanced");
      return root;
   }

   private static String distinctPath(String path, Map<String, Integer> occurrences) {
      int occurrence = occurrences.merge(path, 1, Integer::sum);
      // Preserve existing IDs and give repeated redacted paths their own namespace.
      return occurrence == 1 ? path : "repeat:" + occurrence + ":" + path;
   }

   private static Map<String, Object> topic(String title, String path) {
      return topic(title, path, List.of());
   }

   private static Map<String, Object> topic(String title, String path,
                                            List<Map<String, Object>> children) {
      Map<String, Object> topic = new LinkedHashMap<>();
      topic.put("id", stableId("topic", path));
      topic.put("class", "topic");
      topic.put("title", XmindOutlineExporter.oneLine(title));
      if (!children.isEmpty()) {
         Map<String, Object> childContainer = new LinkedHashMap<>();
         childContainer.put("attached", children);
         topic.put("children", childContainer);
      }
      return topic;
   }

   private static String stableId(String prefix, String path) {
      return prefix + "-" + Sha256.a(prefix + ":" + path).substring(0, 32);
   }

   private static byte[] zip(Map<String, byte[]> entries) {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
         zip.setLevel(Deflater.DEFAULT_COMPRESSION);
         for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            ZipEntry zipEntry = new ZipEntry(entry.getKey());
            zipEntry.setTimeLocal(ZIP_TIME);
            zip.putNextEntry(zipEntry);
            zip.write(entry.getValue());
            zip.closeEntry();
         }
      } catch (IOException e) {
         throw new UncheckedIOException("cannot build .xmind package", e);
      }
      return bytes.toByteArray();
   }

   // ---- FreeMind .mm ----

   private static byte[] freeMind(XmindOutlineExporter.Outline outline) {
      StringBuilder xml = new StringBuilder();
      xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
      xml.append("<map version=\"1.0.1\">\n");
      appendFreeMindNode(xml, outline.rootTitle(),
         XmindOutlineExporter.outlineChildren(outline), 1);
      xml.append("</map>\n");
      return utf8(xml.toString());
   }

   private static void appendFreeMindNode(StringBuilder xml, String text,
                                          List<XmindOutlineExporter.OutlineChild> children,
                                          int indent) {
      String spaces = "  ".repeat(indent);
      xml.append(spaces).append("<node TEXT=\"")
         .append(XmindOutlineExporter.xml(text)).append("\"");
      if (children.isEmpty()) {
         xml.append("/>\n");
         return;
      }
      xml.append(">\n");
      for (XmindOutlineExporter.OutlineChild child : children) {
         appendFreeMindNode(xml, child.text(), child.children(), indent + 1);
      }
      xml.append(spaces).append("</node>\n");
   }

   // ---- offline mind-map HTML ----

   private static byte[] html(XmindOutlineExporter.Outline outline) {
      StringBuilder html = new StringBuilder();
      html.append("<!DOCTYPE html>\n");
      html.append("<html lang=\"zh-CN\">\n");
      html.append("<head>\n");
      html.append("<meta charset=\"UTF-8\">\n");
      html.append("<meta http-equiv=\"Content-Security-Policy\" ")
         .append("content=\"default-src 'none'; style-src 'unsafe-inline'\">\n");
      html.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n");
      html.append("<title>").append(htmlText(outline.rootTitle()))
         .append(" - 测试用例思维导图</title>\n");
      html.append("<style>\n")
         .append(":root{color-scheme:light}*{box-sizing:border-box}")
         .append("body{margin:0;font-family:system-ui,-apple-system,\"Segoe UI\",sans-serif;")
         .append("background:#f6f8fb;color:#1f2933}")
         .append(".mindmap{max-width:1100px;margin:0 auto;padding:32px 20px 64px}")
         .append("h1{font-size:1.8rem;margin:0 0 8px}")
         .append(".subtitle{color:#52606d;margin:0 0 24px}")
         .append(".module{margin-top:20px;padding:16px 20px;background:#fff;")
         .append("border:1px solid #d9e2ec;border-radius:12px}")
         .append(".group{margin:12px 0 0 16px;border-left:3px solid #9fb3c8;padding-left:16px}")
         .append("ul.cases{list-style:none;padding:0;margin:8px 0 0;display:grid;gap:10px}")
         .append("li.case{padding:10px 12px;border-radius:10px;background:#f8fafc;")
         .append("border:1px solid #e4ebf2}")
         .append("li.case.candidate{background:#fff8e6;border-color:#f0c36d}")
         .append(".case-heading{font-weight:600}")
         .append(".case-id{color:#334e68}")
         .append(".badge{display:inline-block;margin-left:8px;padding:1px 8px;")
         .append("border-radius:999px;font-size:.78rem;font-weight:600}")
         .append(".badge.formal{background:#d9f2e3;color:#145c35}")
         .append(".badge.candidate{background:#f0c36d;color:#4a3200}")
         .append("ul.details{margin:8px 0 0;padding-left:18px;color:#52606d;font-size:.92rem}")
         .append("</style>\n");
      html.append("</head>\n<body>\n<main class=\"mindmap\">\n");
      html.append("<h1>").append(htmlText(outline.rootTitle())).append("</h1>\n");
      html.append("<p class=\"subtitle\">离线思维导图视图；正式与候选用例分开标记，")
         .append("分析行和分隔行不是用例。</p>\n");
      for (XmindOutlineExporter.ModuleNode module : outline.modules()) {
         html.append("<section class=\"module\">\n<h2>")
            .append(htmlText(module.title())).append("</h2>\n");
         for (XmindOutlineExporter.GroupNode group : module.groups()) {
            html.append("<div class=\"group\">\n<h3>")
               .append(htmlText(group.title())).append("</h3>\n")
               .append("<ul class=\"cases\">\n");
            for (XmindOutlineExporter.CaseNode value : group.cases()) {
               boolean candidate = value.value().candidate();
               html.append("<li class=\"case ")
                  .append(candidate ? "candidate" : "formal").append("\">\n");
               html.append("<div class=\"case-heading\"><span class=\"case-id\">")
                  .append(htmlText(value.value().caseId())).append("</span> ")
                  .append("<span class=\"case-name\">")
                  .append(htmlText(value.value().title())).append("</span>")
                  .append("<span class=\"badge ")
                  .append(candidate ? "candidate" : "formal").append("\">")
                  .append(candidate ? "候选（未批准）" : "正式")
                  .append("</span></div>\n");
               html.append("<ul class=\"details\">\n");
               for (XmindOutlineExporter.Detail detail : value.details()) {
                  html.append("<li>").append(htmlText(detail.text())).append("</li>\n");
               }
               html.append("</ul>\n</li>\n");
            }
            html.append("</ul>\n</div>\n");
         }
         html.append("</section>\n");
      }
      html.append("</main>\n</body>\n</html>\n");
      return utf8(html.toString());
   }

   private static String htmlText(String text) {
      String line = XmindOutlineExporter.oneLine(text);
      StringBuilder out = new StringBuilder(line.length() + 16);
      for (int offset = 0; offset < line.length(); ) {
         int codePoint = line.codePointAt(offset);
         offset += Character.charCount(codePoint);
         switch (codePoint) {
            case '&' -> out.append("&amp;");
            case '<' -> out.append("&lt;");
            case '>' -> out.append("&gt;");
            case '"' -> out.append("&quot;");
            case '\'' -> out.append("&#39;");
            default -> out.appendCodePoint(codePoint);
         }
      }
      return out.toString();
   }

   private static String json(Object value) {
      return MAPPER.writeValueAsString(value) + "\n";
   }

   private static byte[] utf8(String text) {
      return text.getBytes(StandardCharsets.UTF_8);
   }
}
