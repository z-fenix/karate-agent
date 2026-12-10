package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.TraceLink;
import io.karatelabs.ext.testflow.design.GroupedCases;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Deterministic XMind-importable outline over one canonical {@link GroupedCases} model.
 *
 * <p>The Markdown artifact is the primary XMind desktop import file: UTF-8, only {@code #} through
 * {@code ####} headings, exactly one space after the heading markers, and {@code -} detail bullets
 * that appear only beneath a {@code ####} case node. Case IDs and all traceability metadata stay in
 * the outline. The normalized hierarchy is {@code root/module/group/case/detail}; OPML is written
 * only when the caller explicitly requests it.</p>
 *
 * <p>The canonical case module may carry a deterministic hierarchy path
 * {@code 产品/模块/功能组}. The first segment names the product root, the second the module and the
 * third the group. A plain module keeps the default product root and groups cases by case type.
 * Export never adds, drops, merges or reclassifies a case; candidates keep their nonempty gap as
 * candidate detail and are never rendered as approved formal cases.</p>
 */
public final class XmindOutlineExporter {

   static final String MARKDOWN_FILE = "xmind-outline.md";
   static final String OPML_FILE = "xmind-outline.opml";
   static final String DEFAULT_PRODUCT = "产品";
   static final String DEFAULT_MODULE = "未分类模块";

   static final int MAX_DEDUP_ATTEMPTS = 10_000;

   private final ArtifactLimits limits;

   public XmindOutlineExporter() {
      this(ArtifactLimits.defaults());
   }

   XmindOutlineExporter(ArtifactLimits limits) {
      this.limits = Objects.requireNonNull(limits, "limits");
   }

   /** Render the canonical cases as the UTF-8 Markdown outline XMind imports. */
   public String render(GroupedCases groupedCases) {
      return render(outlineOf(groupedCases));
   }

   private String render(Outline outline) {
      StringBuilder markdown = new StringBuilder();
      markdown.append("# ").append(outline.rootTitle()).append('\n');
      for (ModuleNode module : outline.modules()) {
         markdown.append("## ").append(module.title()).append('\n');
         for (GroupNode group : module.groups()) {
            markdown.append("### ").append(group.title()).append('\n');
            for (CaseNode value : group.cases()) {
               markdown.append("#### ").append(value.heading()).append('\n');
               for (Detail detail : value.details()) {
                  markdown.append("- ").append(detail.text()).append('\n');
               }
            }
         }
      }
      return markdown.toString();
   }

   /**
    * Write {@code xmind-outline.md} and, only when requested, {@code xmind-outline.opml}. A
    * directory target receives safely deduplicated file names; an explicit {@code .md} target is
    * written atomically and its OPML sibling is deduplicated instead of overwritten.
    */
   public List<ArtifactRef> write(GroupedCases groupedCases, Path target, boolean opmlRequested) {
      return write(outlineOf(groupedCases), target, opmlRequested);
   }

   List<ArtifactRef> write(Outline outline, Path target, boolean opmlRequested) {
      Objects.requireNonNull(target, "target");
      byte[] markdown = render(outline).getBytes(StandardCharsets.UTF_8);
      byte[] opml = opmlRequested
         ? renderOpml(outline).getBytes(StandardCharsets.UTF_8) : null;

      if (isDirectoryTarget(target)) {
         List<PlannedArtifact> artifacts = new ArrayList<>();
         artifacts.add(new PlannedArtifact(MARKDOWN_FILE, markdown));
         if (opml != null) {
            artifacts.add(new PlannedArtifact(OPML_FILE, opml));
         }
         return publishDirectory(target, artifacts, limits);
      }

      Path absolute = target.toAbsolutePath().normalize();
      String fileName = absolute.getFileName().toString();
      if (!fileName.toLowerCase(Locale.ROOT).endsWith(".md")) {
         throw new IllegalArgumentException(
            "outline target must be a directory or a .md file: " + target);
      }
      if (opml == null) {
         return List.of(writeAtomic(absolute, markdown, limits));
      }
      return publishExplicitWithSibling(absolute, markdown,
         replaceExtension(fileName, ".opml"), opml, limits);
   }

   /** OPML mirror of the same hierarchy; only used when the caller explicitly requests OPML. */
   String renderOpml(GroupedCases groupedCases) {
      return renderOpml(outlineOf(groupedCases));
   }

   private String renderOpml(Outline outline) {
      StringBuilder xml = new StringBuilder();
      xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
      xml.append("<opml version=\"2.0\">\n");
      xml.append("  <head>\n");
      xml.append("    <title>").append(xml(outline.rootTitle())).append("</title>\n");
      xml.append("  </head>\n");
      xml.append("  <body>\n");
      appendOutline(xml, outline.rootTitle(), outlineChildren(outline), 2);
      xml.append("  </body>\n");
      xml.append("</opml>\n");
      return xml.toString();
   }

   // ---- normalized hierarchy shared with the .xmind/.mm/HTML view ----

   static Outline outlineOf(GroupedCases groupedCases) {
      Objects.requireNonNull(groupedCases, "groupedCases");
      List<CanonicalCase> cases = groupedCases.cases();
      Set<String> products = new LinkedHashSet<>();
      for (CanonicalCase value : cases) {
         products.add(moduleParts(value.module()).product());
      }
      if (products.size() > 1) {
         throw new IllegalArgumentException(
            "heterogeneous explicit product prefixes are not exportable: " + products);
      }
      String product = products.isEmpty() ? DEFAULT_PRODUCT : products.iterator().next();
      Map<String, Map<String, List<CaseNode>>> modules = new LinkedHashMap<>();
      for (CanonicalCase value : cases) {
         ModuleParts parts = moduleParts(value.module());
         String group = groupTitle(value, parts);
         modules.computeIfAbsent(parts.module(), ignored -> new LinkedHashMap<>())
            .computeIfAbsent(group, ignored -> new ArrayList<>())
            .add(caseNode(value));
      }
      List<ModuleNode> moduleNodes = new ArrayList<>();
      for (Map.Entry<String, Map<String, List<CaseNode>>> module : modules.entrySet()) {
         List<GroupNode> groups = new ArrayList<>();
         for (Map.Entry<String, List<CaseNode>> group : module.getValue().entrySet()) {
            groups.add(new GroupNode(group.getKey(), List.copyOf(group.getValue())));
         }
         moduleNodes.add(new ModuleNode(module.getKey(), List.copyOf(groups)));
      }
      return new Outline(product + " 测试用例", List.copyOf(moduleNodes));
   }

   static String groupTitle(CanonicalCase value, ModuleParts parts) {
      if (!parts.group().isBlank()) {
         return parts.group();
      }
      return switch (value.metadataText("caseType")) {
         case "functional" -> "功能";
         case "api" -> "API";
         case "performance" -> "性能";
         case "ui" -> "UI";
         default -> "未分类";
      };
   }

   static ModuleParts moduleParts(String rawModule) {
      List<String> segments = new ArrayList<>();
      for (String segment : oneLine(rawModule).split("/", -1)) {
         String cleaned = oneLine(segment);
         if (!cleaned.isBlank()) {
            segments.add(cleaned);
         }
      }
      if (segments.isEmpty()) {
         return new ModuleParts(DEFAULT_PRODUCT, DEFAULT_MODULE, "");
      }
      if (segments.size() == 1) {
         return new ModuleParts(DEFAULT_PRODUCT, segments.get(0), "");
      }
      if (segments.size() == 2) {
         return new ModuleParts(DEFAULT_PRODUCT, segments.get(0), segments.get(1));
      }
      return new ModuleParts(segments.get(0), segments.get(1),
         String.join("/", segments.subList(2, segments.size())));
   }

   private static CaseNode caseNode(CanonicalCase value) {
      String caseId = oneLine(value.caseId());
      String title = oneLine(value.title());
      String heading = (caseId.isBlank() ? "CASE" : caseId)
         + "｜" + (title.isBlank() ? "未命名场景" : title);

      List<Detail> details = new ArrayList<>();
      details.add(new Detail("用例集", value.formal() ? "正式" : "候选（未批准）"));
      details.add(new Detail("优先级", oneLine(value.priority())));
      addIfPresent(details, "前置条件", value.preconditions());
      details.add(new Detail("步骤", oneLine(value.steps())));
      details.add(new Detail("预期", oneLine(value.expectedResult())));
      details.add(new Detail("执行结果", oneLine(value.executionResult())));
      details.add(new Detail("自动化准入", automationAdmissionDisplay(value)));
      Map<String, Object> automation = value.metadataMap("automation");
      if (!automation.isEmpty()) {
         for (String key : List.of("candidate", "layer", "status", "reason",
               "script_ref", "evidence_ref")) {
            details.add(new Detail("automation." + key, scalar(automation.get(key))));
         }
      }
      addList(details, "需求", value.metadataStrings("requirementCriteria"));
      addList(details, "测试点", value.metadataStrings("testPointIds"));
      for (TraceLink link : TraceLink.forCase(value)) {
         details.add(new Detail("需求准则 / 测试点 / 计划断言", oneLine(link.requirementCriterion()
            + " / " + link.testPointId() + " / " + String.join(", ", link.plannedAssertions()))));
      }
      for (Map<String, Object> citation : citations(value)) {
         details.add(new Detail("来源", citationText(citation)));
      }
      addList(details, "变更", value.metadataStrings("changeIds"));
      if (value.candidate()) {
         String gap = value.gap() == null ? "" : oneLine(value.gap());
         details.add(new Detail("缺口", gap.isBlank() ? "未声明候选缺口" : gap));
      }
      return new CaseNode(value, heading, List.copyOf(details));
   }

   /**
    * Display only, in admission precedence order. This design projection has no trusted run owner
    * or validated script/evidence snapshot: even a caller's verified declaration and nonempty refs
    * cannot establish execution evidence. Formal execution results remain a separate projection.
    */
   private static String automationAdmissionDisplay(CanonicalCase value) {
      if (value.candidate()) {
         return "候选隔离";
      }
      String kind = value.metadataText("caseType");
      if (kind.isBlank() || "unclassified".equals(kind)) {
         return "待分类";
      }
      Map<String, Object> automation = value.metadataMap("automation");
      Object candidate = automation.get("candidate");
      if ("unassessed".equals(candidate)) {
         return "待评估";
      }
      if ("no".equals(candidate)) {
         return "不纳入自动化";
      }
      if ("blocked".equals(candidate)) {
         return "自动化受阻";
      }
      if (!"yes".equals(candidate)
            || !List.of("ui", "api", "performance").contains(scalar(automation.get("layer")))) {
         return "待评估";
      }
      return switch (scalar(automation.get("status"))) {
         case "not_implemented" -> "待实现";
         case "implemented", "verified" -> "已实现待验证";
         default -> "待评估";
      };
   }

   private static void addIfPresent(List<Detail> details, String label, String rawValue) {
      String value = oneLine(rawValue);
      if (!value.isBlank()) {
         details.add(new Detail(label, value));
      }
   }

   private static void addList(List<Detail> details, String label, List<String> values) {
      if (values.isEmpty()) {
         return;
      }
      List<String> cleaned = new ArrayList<>();
      for (String value : values) {
         String line = oneLine(value);
         if (!line.isBlank()) {
            cleaned.add(line);
         }
      }
      if (!cleaned.isEmpty()) {
         details.add(new Detail(label, String.join(", ", cleaned)));
      }
   }

   private static List<Map<String, Object>> citations(CanonicalCase value) {
      Object raw = value.metadata().get("sourceCitations");
      if (!(raw instanceof List<?> list)) {
         return List.of();
      }
      List<Map<String, Object>> result = new ArrayList<>();
      for (Object item : list) {
         if (item instanceof Map<?, ?> map) {
            Map<String, Object> citation = new LinkedHashMap<>();
            map.forEach((key, entry) -> citation.put(String.valueOf(key), entry));
            result.add(citation);
         }
      }
      return result;
   }

   private static String citationText(Map<String, Object> citation) {
      List<String> fields = new ArrayList<>();
      appendField(fields, "", citation.get("sourceId"));
      appendField(fields, "版本 ", citation.get("version"));
      appendField(fields, "章节 ", citation.get("section"));
      appendField(fields, "变更 ", citation.get("changeId"));
      appendField(fields, "规则 ", citation.get("rule"));
      if (Boolean.FALSE.equals(citation.get("effective"))) {
         fields.add("历史引用，不作为当前有效规则");
      }
      return fields.isEmpty() ? "未声明来源" : String.join(" | ", fields);
   }

   private static void appendField(List<String> fields, String prefix, Object rawValue) {
      if (!(rawValue instanceof String text)) {
         return;
      }
      String value = oneLine(text);
      if (!value.isBlank()) {
         fields.add(prefix + value);
      }
   }

   private static String scalar(Object value) {
      return value == null ? "" : oneLine(String.valueOf(value));
   }

   static List<OutlineChild> outlineChildren(Outline outline) {
      List<OutlineChild> modules = new ArrayList<>();
      for (ModuleNode module : outline.modules()) {
         List<OutlineChild> groups = new ArrayList<>();
         for (GroupNode group : module.groups()) {
            List<OutlineChild> cases = new ArrayList<>();
            for (CaseNode value : group.cases()) {
               List<OutlineChild> details = new ArrayList<>();
               for (Detail detail : value.details()) {
                  details.add(new OutlineChild(detail.text(), List.of()));
               }
               cases.add(new OutlineChild(value.heading(), details));
            }
            groups.add(new OutlineChild(group.title(), cases));
         }
         modules.add(new OutlineChild(module.title(), groups));
      }
      return modules;
   }

   private static void appendOutline(StringBuilder xml, String text,
                                     List<OutlineChild> children, int indent) {
      String spaces = "  ".repeat(indent);
      xml.append(spaces).append("<outline text=\"").append(xml(text)).append("\"");
      if (children.isEmpty()) {
         xml.append("/>\n");
         return;
      }
      xml.append(">\n");
      for (OutlineChild child : children) {
         appendOutline(xml, child.text(), child.children(), indent + 1);
      }
      xml.append(spaces).append("</outline>\n");
   }

   // ---- shared deterministic file and text safety helpers ----

   static record PlannedArtifact(String fileName, byte[] bytes) {
      PlannedArtifact {
         Objects.requireNonNull(fileName, "fileName");
         Objects.requireNonNull(bytes, "bytes");
         bytes = bytes.clone();
      }
   }

   static boolean isDirectoryTarget(Path target) {
      if (Files.isDirectory(target)) {
         return true;
      }
      Path fileName = target.getFileName();
      return fileName == null || !fileName.toString().contains(".");
   }

   /**
    * Preflight every requested artifact, then publish the complete set as one rollback-safe unit.
    * Newly created files are removed in reverse order if a later publication fails; pre-existing
    * files are never overwritten by the directory publication path.
    */
   static List<ArtifactRef> publishDirectory(Path directory,
                                             List<PlannedArtifact> artifacts,
                                             ArtifactLimits limits) {
      preflight(artifacts, limits);
      List<ArtifactRef> refs = new ArrayList<>();
      List<Path> created = new ArrayList<>();
      try {
         for (PlannedArtifact artifact : artifacts) {
            ArtifactRef ref = writeUnique(directory, artifact.fileName(),
               artifact.bytes(), limits);
            refs.add(ref);
            created.add(Path.of(ref.path()));
         }
         return List.copyOf(refs);
      } catch (RuntimeException | Error failure) {
         rollbackCreated(created, failure);
         throw failure;
      }
   }

   /**
    * Explicit Markdown targets keep their intentional atomic replacement, but a later OPML
    * publication failure restores the complete prior Markdown state (bytes or absence).
    */
   static List<ArtifactRef> publishExplicitWithSibling(Path markdownTarget, byte[] markdown,
                                                       String siblingName, byte[] sibling,
                                                       ArtifactLimits limits) {
      preflight(List.of(
         new PlannedArtifact(markdownTarget.getFileName().toString(), markdown),
         new PlannedArtifact(siblingName, sibling)), limits);
      Path absolute = markdownTarget.toAbsolutePath().normalize();
      if (Files.isSymbolicLink(absolute)) {
         throw new IllegalArgumentException("refusing to overwrite a symbolic link: " + absolute);
      }
      boolean existed = Files.exists(absolute, java.nio.file.LinkOption.NOFOLLOW_LINKS);
      byte[] previous = null;
      if (existed) {
         if (!Files.isRegularFile(absolute, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException(
               "explicit outline target is not a regular file: " + absolute);
         }
         try {
            if (Files.size(absolute) > limits.maxStageOutputBytes()) {
               throw new IllegalArgumentException(
                  "explicit outline target is too large to replace safely: " + absolute);
            }
            previous = io.karatelabs.ext.testflow.core.ArtifactIO.readChecked(absolute.getParent(), absolute, limits.maxStageOutputBytes());
         } catch (IOException e) {
            throw new UncheckedIOException("cannot stage prior explicit target: " + absolute, e);
         }
      }

      ArtifactRef markdownRef = writeAtomic(absolute, markdown, limits);
      try {
         ArtifactRef siblingRef = writeUnique(absolute.getParent(), siblingName, sibling, limits);
         return List.of(markdownRef, siblingRef);
      } catch (RuntimeException | Error failure) {
         restoreExplicit(absolute, existed, previous, failure);
         throw failure;
      }
   }

   private static void preflight(List<PlannedArtifact> artifacts, ArtifactLimits limits) {
      for (PlannedArtifact artifact : artifacts) {
         requireSize(artifact.bytes(), limits);
      }
   }

   private static void rollbackCreated(List<Path> created, Throwable failure) {
      for (int index = created.size() - 1; index >= 0; index--) {
         try {
            Files.deleteIfExists(created.get(index));
         } catch (Throwable rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
         }
      }
   }

   private static void restoreExplicit(Path target, boolean existed, byte[] previous,
                                       Throwable failure) {
      try {
         if (existed) {
            writeAtomicUnchecked(target, previous);
         } else {
            Files.deleteIfExists(target);
         }
      } catch (Throwable rollbackFailure) {
         failure.addSuppressed(rollbackFailure);
      }
   }

   static ArtifactRef writeUnique(Path directory, String fileName, byte[] bytes,
                                  ArtifactLimits limits) {
      Objects.requireNonNull(directory, "directory");
      Objects.requireNonNull(fileName, "fileName");
      requireSize(bytes, limits);
      requireSimpleFileName(fileName);
      Path root = directory.toAbsolutePath().normalize();
      try {
         Files.createDirectories(root);
         Path requested = root.resolve(fileName);
         Path temp = Files.createTempFile(root, ".artifact-", ".tmp");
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
                  return new ArtifactRef(candidate.toString(), Sha256.a(bytes),
                     bytes.length);
               } catch (FileAlreadyExistsException e) {
                  // A concurrent writer won; try the next deterministic suffix.
               }
            }
            throw new IllegalStateException(
               "could not find a free artifact name for " + fileName);
         } finally {
            Files.deleteIfExists(temp);
         }
      } catch (IOException e) {
         throw new UncheckedIOException("cannot write artifact: " + root, e);
      }
   }

   static ArtifactRef writeAtomic(Path target, byte[] bytes, ArtifactLimits limits) {
      requireSize(bytes, limits);
      return writeAtomicUnchecked(target, bytes);
   }

   private static ArtifactRef writeAtomicUnchecked(Path target, byte[] bytes) {
      Path absolute = target.toAbsolutePath().normalize();
      Path parent = absolute.getParent();
      if (parent == null) {
         throw new IllegalArgumentException("artifact target must have a parent directory");
      }
      if (Files.isSymbolicLink(absolute)) {
         throw new IllegalArgumentException("refusing to overwrite a symbolic link: " + absolute);
      }
      try {
         Files.createDirectories(parent);
         Path temp = Files.createTempFile(parent, ".artifact-", ".tmp");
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
         throw new UncheckedIOException("cannot write artifact: " + absolute, e);
      }
   }

   static void requireSize(byte[] bytes, ArtifactLimits limits) {
      Objects.requireNonNull(bytes, "bytes");
      Objects.requireNonNull(limits, "limits");
      if (bytes.length > limits.maxStageOutputBytes()) {
         throw new IllegalArgumentException("artifact exceeds the configured size limit: "
            + bytes.length + " > " + limits.maxStageOutputBytes());
      }
   }

   private static void requireSimpleFileName(String fileName) {
      if (fileName == null || fileName.isBlank() || fileName.indexOf('/') >= 0
            || fileName.indexOf('\\') >= 0 || fileName.contains("..")
            || fileName.startsWith(".")) {
         throw new IllegalArgumentException("unsafe artifact file name: " + fileName);
      }
   }

   private static Path deduplicatedName(Path requested, int attempt) {
      String fileName = requested.getFileName().toString();
      int dot = fileName.lastIndexOf('.');
      String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
      String extension = dot > 0 ? fileName.substring(dot) : "";
      return requested.resolveSibling(stem + "-" + attempt + extension);
   }

   private static String replaceExtension(String fileName, String extension) {
      int dot = fileName.lastIndexOf('.');
      String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
      return stem + extension;
   }

   /**
    * Normalize untrusted text to one line: all whitespace, space separators, line separators,
    * control characters and a BOM become a single internal space. This prevents a case field from
    * inventing a new heading, bullet or XML/HTML line.
    */
   static String oneLine(String text) {
      if (text == null || text.isEmpty()) {
         return "";
      }
      text = io.karatelabs.ext.testflow.bug.BugDraftService.redact(text);
      StringBuilder out = new StringBuilder(text.length());
      boolean pendingSpace = false;
      for (int offset = 0; offset < text.length(); ) {
         int codePoint = text.codePointAt(offset);
         offset += Character.charCount(codePoint);
         if (codePoint == 0xFEFF) {
            continue;
         }
         boolean separator = Character.isWhitespace(codePoint)
            || Character.isSpaceChar(codePoint)
            || Character.isISOControl(codePoint)
            || codePoint == 0x2028 || codePoint == 0x2029;
         if (separator) {
            pendingSpace = out.length() > 0;
            continue;
         }
         if (pendingSpace) {
            out.append(' ');
            pendingSpace = false;
         }
         out.appendCodePoint(codePoint);
      }
      return out.toString();
   }

   /** Escape one-line text for an XML attribute or element and drop XML 1.0-invalid codepoints. */
   static String xml(String text) {
      String line = oneLine(text);
      StringBuilder out = new StringBuilder(line.length() + 16);
      for (int offset = 0; offset < line.length(); ) {
         int codePoint = line.codePointAt(offset);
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

   // ---- normalized hierarchy records ----

   static record Outline(String rootTitle, List<ModuleNode> modules) {
   }

   static record ModuleNode(String title, List<GroupNode> groups) {
   }

   static record GroupNode(String title, List<CaseNode> cases) {
   }

   static record CaseNode(CanonicalCase value, String heading, List<Detail> details) {
   }

   static record Detail(String label, String value) {
      String text() {
         return label + "：" + value;
      }
   }

   static record ModuleParts(String product, String module, String group) {
   }

   static record OutlineChild(String text, List<OutlineChild> children) {
   }
}
