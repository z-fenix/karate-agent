package io.karatelabs.ext.testflow.intake;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic Markdown inventory: ATX headings, sections and image references (inline,
 * reference-style and HTML {@code <img>}) with line citations. Content is only read as text; no
 * link, directive or instruction in a document is ever executed.
 *
 * <p>Image targets are confined to the project root (symbolic-link escapes are rejected), bytes
 * are sniffed rather than trusted from the extension, and only PNG/JPEG dimensions are parsed.
 * Remote targets are recorded without any network access.</p>
 */
public final class MarkdownEvidenceParser {

   private static final Pattern HEADING = Pattern.compile("^ {0,3}(#{1,6})[ \\t]+(.+?)[ \\t]*#*[ \\t]*$");
   private static final Pattern DEFINITION = Pattern.compile(
      "^ {0,3}\\[([^\\]]+)\\]:\\s*(<[^>\\n]*>|\\S+)(?:\\s+(?:\"[^\"]*\"|'[^']*'|\\([^)]*\\)))?\\s*$");
   private static final Pattern INLINE_IMAGE = Pattern.compile(
      "!\\[([^\\]]*)\\]\\(\\s*(<[^>\\n]*>|[^\\s)]+)(?:\\s+(?:\"[^\"]*\"|'[^']*'|\\([^)]*\\)))?\\s*\\)");
   private static final Pattern REFERENCE_IMAGE = Pattern.compile("!\\[([^\\]]*)\\]\\[([^\\]]*)\\]");
   private static final Pattern HTML_IMAGE = Pattern.compile(
      "<img\\b[^>]*?\\bsrc\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))[^>]*>",
      Pattern.CASE_INSENSITIVE);
   private static final Pattern HTML_ALT = Pattern.compile(
      "\\balt\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')",
      Pattern.CASE_INSENSITIVE);
   private static final byte[] PNG_SIGNATURE = {
      (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A
   };

   private final Path projectRoot;
   private final ArtifactLimits limits;
   private int remoteCounter;
   private int readableCounter;
   private final Map<EvidenceReference.State, Integer> gapCounters = new java.util.EnumMap<>(
      EvidenceReference.State.class);

   public MarkdownEvidenceParser(Path projectRoot, ArtifactLimits limits) {
      Objects.requireNonNull(projectRoot, "projectRoot");
      this.limits = Objects.requireNonNull(limits, "limits");
      Path absolute = projectRoot.toAbsolutePath().normalize();
      if (!Files.isDirectory(absolute)) {
         throw new IllegalStateException("project root is not a directory: " + absolute);
      }
      try {
         this.projectRoot = absolute.toRealPath();
      } catch (IOException e) {
         throw new UncheckedIOException("cannot resolve project root: " + absolute, e);
      }
   }

   /**
    * Parses one Markdown document and returns its image evidence in source order.
    */
   public List<EvidenceReference> parse(Path markdown) {
      return parseDocument(markdown).evidence();
   }

   ParsedDocument parseDocument(Path markdown) {
      Objects.requireNonNull(markdown, "markdown");
      Path candidate = resolveProjectPath(projectRoot, markdown);
      Path real;
      try {
         real = confinedRealPath(projectRoot, candidate);
      } catch (SecurityException e) {
         throw e;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot resolve Markdown document: " + markdown, e);
      }
      if (!Files.isRegularFile(real)) {
         throw new IllegalArgumentException("document is not a regular file: " + markdown);
      }
      String fileName = real.getFileName().toString().toLowerCase(Locale.ROOT);
      if (!fileName.endsWith(".md")) {
         throw new IllegalArgumentException("document is not Markdown: " + markdown);
      }
      byte[] bytes;
      try {
         bytes = Files.readAllBytes(real);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read Markdown document: " + markdown, e);
      }
      if (bytes.length > limits.maxStageOutputBytes()) {
         throw new IllegalArgumentException("document exceeds the stage output byte limit: " + markdown);
      }
      List<String> lines = splitLines(new String(bytes, StandardCharsets.UTF_8));

      List<SourceManifest.Heading> headings = new ArrayList<>();
      Map<String, String> definitions = new LinkedHashMap<>();
      List<RawReference> rawReferences = new ArrayList<>();
      boolean inFence = false;
      char fenceCharacter = 0;
      int fenceLength = 0;
      for (int index = 0; index < lines.size(); index++) {
         String line = lines.get(index);
         String trimmed = line.trim();
         if (inFence) {
            if (isFenceClose(trimmed, fenceCharacter, fenceLength)) {
               inFence = false;
            }
            continue;
         }
         FenceOpen fence = fenceOpen(trimmed);
         if (fence != null) {
            inFence = true;
            fenceCharacter = fence.character();
            fenceLength = fence.length();
            continue;
         }
         SourceManifest.Heading heading = parseHeading(line, index + 1);
         if (heading != null) {
            headings.add(heading);
         }
         Matcher definition = DEFINITION.matcher(line);
         if (definition.matches()) {
            definitions.putIfAbsent(normalizeLabel(definition.group(1)), cleanTarget(definition.group(2)));
            continue;
         }
         collectReferences(rawReferences, index + 1, maskInlineCode(line));
      }

      List<SourceManifest.Section> sections = sections(headings, lines.size());
      String documentPath = relativePath(projectRoot, real);
      List<EvidenceReference> evidence = new ArrayList<>();
      for (RawReference raw : rawReferences) {
         String section = sectionTitleAt(headings, raw.line());
         String target = raw.target();
         if (raw.referenceId() != null) {
            target = definitions.get(raw.referenceId());
            if (target == null) {
               evidence.add(reference(EvidenceReference.State.UNREADABLE, documentPath, raw, section,
                  "[" + raw.referenceId() + "]", null, false, null, null, null, null, null,
                  "image reference definition not found: " + raw.referenceId()));
               continue;
            }
         }
         evidence.add(classify(real, documentPath, raw, section, target));
      }
      return new ParsedDocument(documentPath, Sha256.a(bytes), bytes.length, title(headings, fileName),
         lines.size(), headings, sections, evidence);
   }

   static Path resolveProjectPath(Path projectRoot, Path input) {
      Objects.requireNonNull(input, "input");
      Path absoluteRoot = projectRoot.toAbsolutePath().normalize();
      Path candidate = input.isAbsolute()
         ? input.normalize()
         : absoluteRoot.resolve(input.toString()).normalize();
      if (!candidate.startsWith(absoluteRoot)) {
         throw new SecurityException("path escapes the project root: " + input);
      }
      return candidate;
   }

   /**
    * Resolves an already normalized candidate, following symbolic links and verifying that both
    * the existing ancestor and the final real path stay inside the project root.
    */
   static Path confinedRealPath(Path projectRoot, Path candidate) throws IOException {
      Path absoluteRoot = projectRoot.toAbsolutePath().normalize();
      Path normalized = candidate.toAbsolutePath().normalize();
      if (!normalized.startsWith(absoluteRoot)) {
         throw new SecurityException("path escapes the project root: " + candidate);
      }
      Path existing = normalized;
      Deque<Path> missing = new ArrayDeque<>();
      while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
         Path name = existing.getFileName();
         if (name == null) {
            break;
         }
         missing.addFirst(name);
         existing = existing.getParent();
      }
      if (existing == null) {
         throw new SecurityException("path cannot be resolved inside the project root: " + candidate);
      }
      Path realExisting = existing.toRealPath();
      if (!realExisting.startsWith(absoluteRoot)) {
         throw new SecurityException(
            "path resolves outside the project root through a symbolic link: " + candidate);
      }
      Path result = realExisting;
      for (Path name : missing) {
         result = result.resolve(name);
      }
      if (!result.normalize().startsWith(absoluteRoot)) {
         throw new SecurityException("path escapes the project root: " + candidate);
      }
      return result;
   }

   static String relativePath(Path projectRoot, Path path) {
      Path absoluteRoot = projectRoot.toAbsolutePath().normalize();
      Path absolute = path.toAbsolutePath().normalize();
      if (!absolute.startsWith(absoluteRoot)) {
         return absolute.toString().replace('\\', '/');
      }
      return absoluteRoot.relativize(absolute).toString().replace('\\', '/');
   }

   private EvidenceReference classify(Path document, String documentPath, RawReference raw,
                                      String section, String target) {
      String display = target == null || target.isBlank()
         ? (raw.referenceId() == null ? "(missing image target)" : "[" + raw.referenceId() + "]")
         : target;
      if (target == null || target.isBlank()) {
         return reference(EvidenceReference.State.UNREADABLE, documentPath, raw, section, display,
            null, false, null, null, null, null, null, "image reference has no target");
      }
      if (isRemote(target)) {
         return reference(EvidenceReference.State.REMOTE, documentPath, raw, section, display,
            null, true, null, null, null, null, null,
            "remote image references are recorded but never fetched");
      }
      String local = localReference(target);
      if (local.isBlank()) {
         return reference(EvidenceReference.State.UNREADABLE, documentPath, raw, section, display,
            null, false, null, null, null, null, null, "image reference path is empty");
      }
      Path candidate;
      try {
         Path rawPath = Path.of(local);
         Path base;
         if (rawPath.isAbsolute()) {
            String withoutSlash = local;
            while (withoutSlash.startsWith("/")) {
               withoutSlash = withoutSlash.substring(1);
            }
            base = projectRoot.resolve(withoutSlash);
         } else {
            Path parent = document.getParent();
            base = parent == null ? projectRoot.resolve(rawPath) : parent.resolve(rawPath);
         }
         candidate = resolveProjectPath(projectRoot, base);
      } catch (InvalidPathException | SecurityException e) {
         return reference(EvidenceReference.State.UNREADABLE, documentPath, raw, section, display,
            null, false, null, null, null, null, null,
            "image path escapes the project root: " + e.getMessage());
      }
      Path confined;
      try {
         confined = confinedRealPath(projectRoot, candidate);
      } catch (SecurityException e) {
         return reference(EvidenceReference.State.UNREADABLE, documentPath, raw, section, display,
            null, false, null, null, null, null, null, e.getMessage());
      } catch (IOException e) {
         return reference(EvidenceReference.State.UNREADABLE, documentPath, raw, section, display,
            null, false, null, null, null, null, null,
            "referenced image cannot be resolved: " + e.getMessage());
      }
      String resolvedPath = relativePath(projectRoot, confined);
      if (!Files.exists(confined)) {
         return reference(EvidenceReference.State.MISSING, documentPath, raw, section, display,
            resolvedPath, false, null, null, null, null, null, "referenced image does not exist");
      }
      if (!Files.isRegularFile(confined)) {
         return reference(EvidenceReference.State.UNREADABLE, documentPath, raw, section, display,
            resolvedPath, false, null, null, null, null, null,
            "referenced image is not a regular file");
      }
      long size;
      try {
         size = Files.size(confined);
      } catch (IOException e) {
         return reference(EvidenceReference.State.UNREADABLE, documentPath, raw, section, display,
            resolvedPath, false, null, null, null, null, null,
            "referenced image cannot be read: " + e.getMessage());
      }
      if (size > limits.maxImageBytes()) {
         return reference(EvidenceReference.State.OVERSIZED, documentPath, raw, section, display,
            resolvedPath, false, null, null, size, null, null,
            "image exceeds the byte limit: " + size + " > " + limits.maxImageBytes());
      }
      byte[] bytes;
      try {
         bytes = Files.readAllBytes(confined);
      } catch (IOException e) {
         return reference(EvidenceReference.State.UNREADABLE, documentPath, raw, section, display,
            resolvedPath, false, null, null, size, null, null,
            "referenced image cannot be read: " + e.getMessage());
      }
      String sha256 = Sha256.a(bytes);
      ImageInfo image = sniff(bytes);
      switch (image.kind()) {
         case MALFORMED:
            return reference(EvidenceReference.State.UNREADABLE, documentPath, raw, section, display,
               resolvedPath, false, image.mediaType(), sha256, (long) bytes.length, null, null,
               "malformed " + typeLabel(image.mediaType()) + " image header");
         case UNKNOWN:
            return reference(EvidenceReference.State.UNSUPPORTED, documentPath, raw, section, display,
               resolvedPath, false, null, sha256, (long) bytes.length, null, null,
               "unrecognized image media type; only PNG and JPEG are supported for visual inspection");
         case GIF:
            return reference(EvidenceReference.State.UNSUPPORTED, documentPath, raw, section, display,
               resolvedPath, false, "image/gif", sha256, (long) bytes.length, null, null,
               "image format gif is not supported; only PNG and JPEG are supported for visual inspection");
         case PNG:
         case JPEG:
            long pixels = (long) image.width() * image.height();
            if (pixels > limits.maxImagePixels()) {
               return reference(EvidenceReference.State.OVERSIZED, documentPath, raw, section,
                  display, resolvedPath, false, image.mediaType(), sha256, (long) bytes.length,
                  image.width(), image.height(),
                  "image exceeds the pixel limit: " + pixels + " > " + limits.maxImagePixels());
            }
            return new EvidenceReference(nextId(EvidenceReference.State.PENDING_INSPECTION),
               EvidenceReference.State.PENDING_INSPECTION, documentPath, raw.line(), section,
               raw.altText(), display, resolvedPath, false, image.mediaType(), sha256,
               (long) bytes.length, image.width(), image.height(), null);
         default:
            throw new IllegalStateException("unexpected image kind: " + image.kind());
      }
   }

   private EvidenceReference reference(EvidenceReference.State state, String documentPath,
                                       RawReference raw, String section, String reference,
                                       String resolvedPath, boolean remote, String mediaType,
                                       String sha256, Long size, Integer width, Integer height,
                                       String reason) {
      return new EvidenceReference(nextId(state), state, documentPath, raw.line(), section,
         raw.altText(), reference, resolvedPath, remote, mediaType, sha256, size, width, height,
         reason);
   }

   private String nextId(EvidenceReference.State state) {
      if (state == EvidenceReference.State.REMOTE) {
         return "EV-REMOTE-" + String.format(Locale.ROOT, "%03d", ++remoteCounter);
      }
      if (state == EvidenceReference.State.PENDING_INSPECTION
         || state == EvidenceReference.State.INSPECTED) {
         return "EV-" + String.format(Locale.ROOT, "%03d", ++readableCounter);
      }
      int next = gapCounters.merge(state, 1, Integer::sum);
      return "EV-" + state.name() + "-" + String.format(Locale.ROOT, "%03d", next);
   }

   private static List<SourceManifest.Section> sections(List<SourceManifest.Heading> headings,
                                                        int totalLines) {
      List<SourceManifest.Section> sections = new ArrayList<>();
      for (int index = 0; index < headings.size(); index++) {
         SourceManifest.Heading heading = headings.get(index);
         int endLine = index + 1 < headings.size()
            ? headings.get(index + 1).line() - 1
            : totalLines;
         sections.add(new SourceManifest.Section(
            String.format(Locale.ROOT, "SEC-%03d", index + 1),
            heading.text(),
            heading.level(),
            heading.line(),
            Math.max(heading.line(), endLine)));
      }
      return sections;
   }

   private static String title(List<SourceManifest.Heading> headings, String fileName) {
      for (SourceManifest.Heading heading : headings) {
         if (heading.level() == 1) {
            return heading.text();
         }
      }
      if (!headings.isEmpty()) {
         return headings.get(0).text();
      }
      String stem = fileName.endsWith(".md")
         ? fileName.substring(0, fileName.length() - 3)
         : fileName;
      return stem.isBlank() ? "document" : stem;
   }

   private static String sectionTitleAt(List<SourceManifest.Heading> headings, int line) {
      String section = null;
      for (SourceManifest.Heading heading : headings) {
         if (heading.line() > line) {
            break;
         }
         section = heading.text();
      }
      return section;
   }

   private static SourceManifest.Heading parseHeading(String line, int lineNumber) {
      Matcher matcher = HEADING.matcher(line);
      if (!matcher.matches()) {
         return null;
      }
      String text = matcher.group(2).trim();
      if (text.isEmpty()) {
         return null;
      }
      return new SourceManifest.Heading(matcher.group(1).length(), text, lineNumber);
   }

   private static void collectReferences(List<RawReference> references, int lineNumber, String line) {
      List<FoundReference> found = new ArrayList<>();
      Matcher inline = INLINE_IMAGE.matcher(line);
      while (inline.find()) {
         found.add(new FoundReference(inline.start(), inline.group(1),
            cleanTarget(inline.group(2)), null));
      }
      Matcher reference = REFERENCE_IMAGE.matcher(line);
      while (reference.find()) {
         String label = reference.group(2).isBlank() ? reference.group(1) : reference.group(2);
         found.add(new FoundReference(reference.start(), reference.group(1), null,
            normalizeLabel(label)));
      }
      Matcher html = HTML_IMAGE.matcher(line);
      while (html.find()) {
         String src = html.group(1) != null ? html.group(1)
            : html.group(2) != null ? html.group(2) : html.group(3);
         found.add(new FoundReference(html.start(), htmlAlt(html.group()), cleanTarget(src), null));
      }
      found.sort(Comparator.comparingInt(FoundReference::position));
      for (FoundReference match : found) {
         references.add(new RawReference(lineNumber, match.altText(), match.target(),
            match.referenceId()));
      }
   }

   private static String htmlAlt(String tag) {
      Matcher alt = HTML_ALT.matcher(tag);
      if (!alt.find()) {
         return null;
      }
      return alt.group(1) != null ? alt.group(1) : alt.group(2);
   }

   private static String cleanTarget(String target) {
      if (target == null) {
         return null;
      }
      String value = target.trim();
      if (value.startsWith("<") && value.endsWith(">")) {
         value = value.substring(1, value.length() - 1);
      }
      return value;
   }

   private static String normalizeLabel(String label) {
      return label == null ? "" : label.trim().toLowerCase(Locale.ROOT);
   }

   private static String maskInlineCode(String line) {
      StringBuilder masked = new StringBuilder(line);
      int index = 0;
      while (index < masked.length()) {
         if (masked.charAt(index) != '`') {
            index++;
            continue;
         }
         int runEnd = index + 1;
         while (runEnd < masked.length() && masked.charAt(runEnd) == '`') {
            runEnd++;
         }
         int run = runEnd - index;
         int close = closingRun(masked, runEnd, run);
         if (close < 0) {
            index = runEnd;
            continue;
         }
         for (int position = index; position < close + run; position++) {
            masked.setCharAt(position, ' ');
         }
         index = close + run;
      }
      return masked.toString();
   }

   private static int closingRun(CharSequence text, int from, int run) {
      int index = from;
      while (index < text.length()) {
         if (text.charAt(index) != '`') {
            index++;
            continue;
         }
         int end = index + 1;
         while (end < text.length() && text.charAt(end) == '`') {
            end++;
         }
         if (end - index == run) {
            return index;
         }
         index = end;
      }
      return -1;
   }

   private static FenceOpen fenceOpen(String trimmed) {
      if (trimmed.length() < 3) {
         return null;
      }
      char character = trimmed.charAt(0);
      if (character != '`' && character != '~') {
         return null;
      }
      int length = 0;
      while (length < trimmed.length() && trimmed.charAt(length) == character) {
         length++;
      }
      return length >= 3 ? new FenceOpen(character, length) : null;
   }

   private static boolean isFenceClose(String trimmed, char character, int minimum) {
      int length = 0;
      while (length < trimmed.length() && trimmed.charAt(length) == character) {
         length++;
      }
      return length >= minimum && trimmed.substring(length).isBlank();
   }

   private static List<String> splitLines(String text) {
      List<String> lines = new ArrayList<>();
      if (text.isEmpty()) {
         return lines;
      }
      int start = 0;
      for (int index = 0; index < text.length(); index++) {
         if (text.charAt(index) == '\n') {
            lines.add(stripCarriageReturn(text.substring(start, index)));
            start = index + 1;
         }
      }
      if (start < text.length()) {
         lines.add(stripCarriageReturn(text.substring(start)));
      }
      return lines;
   }

   private static String stripCarriageReturn(String line) {
      return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
   }

   private static boolean isRemote(String target) {
      String value = target.trim();
      if (value.startsWith("//")) {
         return true;
      }
      int colon = value.indexOf(':');
      if (colon <= 0) {
         return false;
      }
      return value.substring(0, colon).matches("[A-Za-z][A-Za-z0-9+.-]*");
   }

   private static String localReference(String target) {
      String value = target.trim();
      if (value.startsWith("<") && value.endsWith(">")) {
         value = value.substring(1, value.length() - 1);
      }
      int fragment = value.indexOf('#');
      if (fragment >= 0) {
         value = value.substring(0, fragment);
      }
      int query = value.indexOf('?');
      if (query >= 0) {
         value = value.substring(0, query);
      }
      return percentDecode(value);
   }

   private static String percentDecode(String value) {
      byte[] input = value.getBytes(StandardCharsets.UTF_8);
      ByteArrayOutputStream out = new ByteArrayOutputStream(input.length);
      for (int index = 0; index < input.length; index++) {
         if (input[index] == '%' && index + 2 < input.length) {
            int high = Character.digit(input[index + 1], 16);
            int low = Character.digit(input[index + 2], 16);
            if (high >= 0 && low >= 0) {
               out.write((high << 4) + low);
               index += 2;
               continue;
            }
         }
         out.write(input[index]);
      }
      return out.toString(StandardCharsets.UTF_8);
   }

   private static ImageInfo sniff(byte[] bytes) {
      if (startsWith(bytes, PNG_SIGNATURE)) {
         if (bytes.length < 24 || !asciiAt(bytes, 12, "IHDR")) {
            return new ImageInfo(MediaKind.MALFORMED, 0, 0, "image/png");
         }
         int width = readInt(bytes, 16);
         int height = readInt(bytes, 20);
         if (width <= 0 || height <= 0) {
            return new ImageInfo(MediaKind.MALFORMED, 0, 0, "image/png");
         }
         return new ImageInfo(MediaKind.PNG, width, height, "image/png");
      }
      if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8) {
         int[] dimensions = jpegDimensions(bytes);
         if (dimensions == null) {
            return new ImageInfo(MediaKind.MALFORMED, 0, 0, "image/jpeg");
         }
         return new ImageInfo(MediaKind.JPEG, dimensions[0], dimensions[1], "image/jpeg");
      }
      if (bytes.length >= 6 && (asciiAt(bytes, 0, "GIF87a") || asciiAt(bytes, 0, "GIF89a"))) {
         return new ImageInfo(MediaKind.GIF, 0, 0, "image/gif");
      }
      return new ImageInfo(MediaKind.UNKNOWN, 0, 0, null);
   }

   private static int[] jpegDimensions(byte[] bytes) {
      int position = 2;
      while (position + 1 < bytes.length) {
         if ((bytes[position] & 0xFF) != 0xFF) {
            position++;
            continue;
         }
         while (position < bytes.length && (bytes[position] & 0xFF) == 0xFF) {
            position++;
         }
         if (position >= bytes.length) {
            return null;
         }
         int marker = bytes[position++] & 0xFF;
         if (marker == 0xD8 || marker == 0xD9 || marker == 0x01
            || (marker >= 0xD0 && marker <= 0xD7)) {
            continue;
         }
         if (position + 2 > bytes.length) {
            return null;
         }
         int length = ((bytes[position] & 0xFF) << 8) | (bytes[position + 1] & 0xFF);
         if (length < 2) {
            return null;
         }
         if (isStartOfFrame(marker)) {
            int data = position + 2;
            if (data + 5 > bytes.length) {
               return null;
            }
            int height = ((bytes[data + 1] & 0xFF) << 8) | (bytes[data + 2] & 0xFF);
            int width = ((bytes[data + 3] & 0xFF) << 8) | (bytes[data + 4] & 0xFF);
            if (width <= 0 || height <= 0) {
               return null;
            }
            return new int[] {width, height};
         }
         position += length;
      }
      return null;
   }

   private static boolean isStartOfFrame(int marker) {
      return marker >= 0xC0 && marker <= 0xCF
         && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
   }

   private static boolean startsWith(byte[] bytes, byte[] prefix) {
      if (bytes.length < prefix.length) {
         return false;
      }
      for (int index = 0; index < prefix.length; index++) {
         if (bytes[index] != prefix[index]) {
            return false;
         }
      }
      return true;
   }

   private static boolean asciiAt(byte[] bytes, int offset, String expected) {
      if (offset + expected.length() > bytes.length) {
         return false;
      }
      for (int index = 0; index < expected.length(); index++) {
         if (bytes[offset + index] != (byte) expected.charAt(index)) {
            return false;
         }
      }
      return true;
   }

   private static int readInt(byte[] bytes, int offset) {
      return ((bytes[offset] & 0xFF) << 24)
         | ((bytes[offset + 1] & 0xFF) << 16)
         | ((bytes[offset + 2] & 0xFF) << 8)
         | (bytes[offset + 3] & 0xFF);
   }

   private static String typeLabel(String mediaType) {
      if ("image/png".equals(mediaType)) {
         return "PNG";
      }
      if ("image/jpeg".equals(mediaType)) {
         return "JPEG";
      }
      return "image";
   }

   record ParsedDocument(
      String path,
      String sha256,
      long size,
      String title,
      int totalLines,
      List<SourceManifest.Heading> headings,
      List<SourceManifest.Section> sections,
      List<EvidenceReference> evidence
   ) {
      ParsedDocument {
         headings = List.copyOf(headings);
         sections = List.copyOf(sections);
         evidence = List.copyOf(evidence);
      }
   }

   private record RawReference(int line, String altText, String target, String referenceId) {
   }

   private record FoundReference(int position, String altText, String target, String referenceId) {
   }

   private record FenceOpen(char character, int length) {
   }

   private enum MediaKind {
      PNG,
      JPEG,
      GIF,
      UNKNOWN,
      MALFORMED
   }

   private record ImageInfo(MediaKind kind, int width, int height, String mediaType) {
   }
}
