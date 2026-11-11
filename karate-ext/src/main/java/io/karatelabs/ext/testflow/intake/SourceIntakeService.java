package io.karatelabs.ext.testflow.intake;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import tools.jackson.databind.json.JsonMapper;

/**
 * Secure, deterministic intake of explicit Markdown product documents and prototype image
 * evidence.
 *
 * <p>The service never selects a sample document, never fetches a remote image, never executes
 * document content, and confines every path (including symbolic-link targets) to the project
 * root. Outputs are written atomically with {@link Workspace#replaceAtomic} and contain no
 * timestamps.</p>
 */
public final class SourceIntakeService {

   public static final String AUXILIARY_SCHEMA = "karate-test-flow-auxiliary-inputs/v1";
   public static final String OBSERVATIONS_SCHEMA = "karate-test-flow-document-observations/v1";

   private static final List<String> EXCLUDED_SEGMENTS = List.of(
      ".git", ".superpowers", ".gradle", ".idea", "test-flows", "target", "node_modules", "build");

   private final Workspace workspace;
   private final PrototypePageMatrixValidator pageMatrixValidator = new PrototypePageMatrixValidator();
   private final JsonMapper mapper = JsonMapper.builder().build();

   public SourceIntakeService(Workspace workspace) {
      this.workspace = Objects.requireNonNull(workspace, "workspace");
   }

   public IntakeResult intake(IntakeRequest request) {
      Objects.requireNonNull(request, "request");
      ArtifactLimits limits = request.limits();
      if ((long) request.documents().size() + request.auxiliaryInputs().size() > limits.maxFiles())
         return IntakeResult.blocked(List.of(ValidationIssue.of("file-count-limit", "selected intake files exceed the configured limit")));
      if (request.documents().isEmpty()) {
         return IntakeResult.inputRequired(candidateDocuments(), List.of());
      }

      List<ValidationIssue> inputIssues = new ArrayList<>();
      List<ValidationIssue> blockingIssues = new ArrayList<>();
      List<Path> documents = loadDocuments(request.documents(), limits, inputIssues, blockingIssues);
      if (!blockingIssues.isEmpty()) {
         return IntakeResult.blocked(blockingIssues);
      }
      if (!inputIssues.isEmpty()) {
         return IntakeResult.inputRequired(candidateDocuments(), inputIssues);
      }
      List<PrototypeInventory> inventories = new ArrayList<>();
      List<SourceManifest.AuxiliaryInput> auxiliary = loadAuxiliary(request.auxiliaryInputs(), limits,
         blockingIssues, inventories);
      if (!blockingIssues.isEmpty()) {
         return IntakeResult.blocked(blockingIssues);
      }

      MarkdownEvidenceParser parser = new MarkdownEvidenceParser(workspace.projectRoot(), limits);
      List<MarkdownEvidenceParser.ParsedDocument> parsed = new ArrayList<>();
      for (Path document : documents) {
         parsed.add(parser.parseDocument(document));
      }
      List<EvidenceReference> evidence = parsed.stream()
         .flatMap(document -> document.evidence().stream())
         .toList();

      if ((long) documents.size() + auxiliary.size() + evidence.size() > limits.maxFiles()) {
         return IntakeResult.blocked(List.of(ValidationIssue.of("file-count-limit",
            "intake references " + (documents.size() + auxiliary.size() + evidence.size())
               + " files but the limit is " + limits.maxFiles())));
      }
      if (evidence.size() > limits.maxAttachments()) {
         return IntakeResult.blocked(List.of(ValidationIssue.of("attachment-limit",
            "intake references " + evidence.size() + " image attachments but the limit is "
               + limits.maxAttachments())));
      }

      SourceManifest sourceManifest = new SourceManifest(SourceManifest.SCHEMA, workspace.flowId(),
         sourceDocuments(parsed), auxiliary);
      EvidenceManifest evidenceManifest = new EvidenceManifest(EvidenceManifest.SCHEMA,
         workspace.flowId(), evidence);

      Map<String, byte[]> outputs = new LinkedHashMap<>();
      outputs.put("source/source-manifest.json", jsonBytes(sourceManifest.toMap()));
      outputs.put("source/evidence-manifest.json", jsonBytes(evidenceManifest.toMap()));
      outputs.put("source/auxiliary-input-manifest.json", jsonBytes(auxiliaryManifest(auxiliary)));
      if (!inventories.isEmpty()) outputs.put("source/prototype-inventory.json", jsonBytes(Map.of(
         "schema", "karate-test-flow-prototype-inventory/v1", "inventories",
         inventories.stream().map(PrototypeInventory::toMap).toList())));
      outputs.put("source/document-observations.json", jsonBytes(observations(parsed)));
      byte[] pageMatrix = jsonBytes(pageMatrix(parsed, evidence));
      outputs.put("source/prototype-page-matrix.json", pageMatrix);

      long totalBytes = 0;
      for (byte[] content : outputs.values()) {
         totalBytes += content.length;
      }
      if (totalBytes > limits.maxStageOutputBytes()) {
         return IntakeResult.blocked(List.of(ValidationIssue.of("stage-output-limit",
            "intake output is " + totalBytes + " bytes but the limit is "
               + limits.maxStageOutputBytes())));
      }

      List<ValidationIssue> matrixIssues = pageMatrixValidator.validate(mapper.readTree(pageMatrix));
      if (!matrixIssues.isEmpty()) {
         return IntakeResult.blocked(matrixIssues);
      }

      List<ArtifactRef> artifacts = new ArrayList<>();
      for (Map.Entry<String, byte[]> output : outputs.entrySet()) {
         artifacts.add(workspace.replaceAtomic(output.getKey(), output.getValue()));
      }
      return IntakeResult.ready(sourceManifest, evidenceManifest, artifacts);
   }

   private List<Path> loadDocuments(List<Path> inputs, ArtifactLimits limits,
                                    List<ValidationIssue> inputIssues,
                                    List<ValidationIssue> blockingIssues) {
      List<Path> documents = new ArrayList<>();
      Set<Path> seen = new HashSet<>();
      for (Path input : inputs) {
         Path candidate;
         try {
            candidate = MarkdownEvidenceParser.resolveProjectPath(workspace.projectRoot(), input);
         } catch (SecurityException e) {
            blockingIssues.add(ValidationIssue.at("path-escape", input.toString(), e.getMessage()));
            continue;
         }
         String display = displayPath(candidate);
         Path real;
         try {
            real = MarkdownEvidenceParser.confinedRealPath(workspace.projectRoot(), candidate);
         } catch (SecurityException e) {
            blockingIssues.add(ValidationIssue.at("path-escape", display, e.getMessage()));
            continue;
         } catch (IOException e) {
            inputIssues.add(ValidationIssue.at("unreadable-document", display,
               "document cannot be resolved: " + e.getMessage()));
            continue;
         }
         if (!Files.exists(real)) {
            if (Files.isSymbolicLink(candidate) || Files.isSymbolicLink(real)) {
               inputIssues.add(ValidationIssue.at("unreadable-document", display,
                  "document is a dangling symbolic link"));
            } else {
               inputIssues.add(ValidationIssue.at("missing-document", display,
                  "document does not exist"));
            }
            continue;
         }
         if (!Files.isRegularFile(real)) {
            inputIssues.add(ValidationIssue.at("not-regular-document", display,
               "document is not a regular file"));
            continue;
         }
         if (!real.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".md")) {
            inputIssues.add(ValidationIssue.at("unsupported-document-format", display,
               "only explicit .md documents are supported"));
            continue;
         }
         try {
            long size = Files.size(real);
            if (size > limits.maxStageOutputBytes()) {
               blockingIssues.add(ValidationIssue.at("oversized-document", display,
                  "document is " + size + " bytes but the limit is " + limits.maxStageOutputBytes()));
               continue;
            }
         } catch (IOException e) {
            inputIssues.add(ValidationIssue.at("unreadable-document", display,
               "document cannot be read: " + e.getMessage()));
            continue;
         }
         if (!seen.add(real)) {
            blockingIssues.add(ValidationIssue.at("duplicate-document", display,
               "document was selected more than once"));
            continue;
         }
         documents.add(real);
      }
      return documents;
   }

   private List<SourceManifest.AuxiliaryInput> loadAuxiliary(List<Path> inputs, ArtifactLimits limits,
                                                             List<ValidationIssue> blockingIssues,
                                                             List<PrototypeInventory> inventories) {
      List<SourceManifest.AuxiliaryInput> auxiliary = new ArrayList<>();
      Set<Path> seen = new HashSet<>();
      for (Path input : inputs) {
         Path candidate;
         try {
            candidate = MarkdownEvidenceParser.resolveProjectPath(workspace.projectRoot(), input);
         } catch (SecurityException e) {
            blockingIssues.add(ValidationIssue.at("path-escape", input.toString(), e.getMessage()));
            continue;
         }
         String display = displayPath(candidate);
         Path real;
         try {
            real = MarkdownEvidenceParser.confinedRealPath(workspace.projectRoot(), candidate);
         } catch (SecurityException e) {
            blockingIssues.add(ValidationIssue.at("path-escape", display, e.getMessage()));
            continue;
         } catch (IOException e) {
            blockingIssues.add(ValidationIssue.at("unreadable-auxiliary-input", display,
               "auxiliary input cannot be resolved: " + e.getMessage()));
            continue;
         }
         if (!Files.exists(real)) {
            blockingIssues.add(ValidationIssue.at("missing-auxiliary-input", display,
               "auxiliary input does not exist"));
            continue;
         }
         if (!Files.isRegularFile(real)) {
            blockingIssues.add(ValidationIssue.at("unreadable-auxiliary-input", display,
               "auxiliary input is not a regular file"));
            continue;
         }
         String format = SourceManifest.formatOf(real.getFileName().toString());
         if (format == null) {
            blockingIssues.add(ValidationIssue.at("unsupported-auxiliary-input", display,
               "only .txt/.json/.csv/.yaml/.yml/.proto/.feature inert auxiliary inputs are indexed"));
            continue;
         }
         if (!seen.add(real)) {
            blockingIssues.add(ValidationIssue.at("duplicate-auxiliary-input", display,
               "auxiliary input was selected more than once"));
            continue;
         }
         byte[] bytes;
         try {
            long size = Files.size(real);
            if (size > limits.maxStageOutputBytes()) {
               blockingIssues.add(ValidationIssue.at("oversized-auxiliary-input", display,
                  "auxiliary input is " + size + " bytes but the limit is "
                     + limits.maxStageOutputBytes()));
               continue;
            }
            bytes = io.karatelabs.ext.testflow.core.ArtifactIO.read(workspace.projectRoot(), candidate,
               limits.maxStageOutputBytes());
         } catch (IOException | IllegalArgumentException e) {
            blockingIssues.add(ValidationIssue.at("unreadable-auxiliary-input", display,
               "auxiliary input cannot be read safely"));
            continue;
         }
         if ("json".equals(format)) {
            Object value;
            try { value = io.karatelabs.ext.testflow.core.InputBudget.parseJson(bytes, limits); }
            catch (RuntimeException invalid) {
               blockingIssues.add(ValidationIssue.at("invalid-auxiliary-json", display,
                  "explicit JSON input is malformed or exceeds structural limits"));
               continue;
            }
            if (value instanceof Map<?, ?> map && (map.containsKey("roots") || map.containsKey("pages"))) {
               try { inventories.add(new PencilSnapshotImporter(workspace.projectRoot(), limits).importJson(candidate)); }
               catch (IllegalArgumentException e) {
                  blockingIssues.add(ValidationIssue.at("invalid-pencil-snapshot", display, e.getMessage()));
                  continue;
               }
            }
         }
         auxiliary.add(new SourceManifest.AuxiliaryInput(
            MarkdownEvidenceParser.relativePath(workspace.projectRoot(), real),
            format,
            Sha256.a(bytes),
            bytes.length));
      }
      return auxiliary;
   }

   private List<String> candidateDocuments() {
      try (Stream<Path> paths = Files.walk(workspace.projectRoot())) {
         return paths.filter(Files::isRegularFile)
            .filter(path -> !underExcludedSegment(path))
            .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".md"))
            .map(path -> MarkdownEvidenceParser.relativePath(workspace.projectRoot(), path))
            .sorted()
            .toList();
      } catch (IOException e) {
         throw new UncheckedIOException("cannot list candidate Markdown documents", e);
      }
   }

   private boolean underExcludedSegment(Path path) {
      Path relative = workspace.projectRoot().relativize(path);
      for (Path segment : relative) {
         if (EXCLUDED_SEGMENTS.contains(segment.toString())) {
            return true;
         }
      }
      return false;
   }

   private static List<SourceManifest.SourceDocument> sourceDocuments(
      List<MarkdownEvidenceParser.ParsedDocument> parsed) {
      return parsed.stream()
         .map(document -> new SourceManifest.SourceDocument(document.path(), document.sha256(),
            document.size(), document.title(), document.headings(), document.sections()))
         .toList();
   }

   private Map<String, Object> auxiliaryManifest(List<SourceManifest.AuxiliaryInput> auxiliary) {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("schema", AUXILIARY_SCHEMA);
      map.put("flowId", workspace.flowId());
      map.put("inputs", auxiliary.stream().map(SourceManifest.AuxiliaryInput::toMap).toList());
      return map;
   }

   private Map<String, Object> observations(List<MarkdownEvidenceParser.ParsedDocument> parsed) {
      int factCounter = 1;
      List<Map<String, Object>> documents = new ArrayList<>();
      for (MarkdownEvidenceParser.ParsedDocument document : parsed) {
         List<ObservedFact> facts = new ArrayList<>();
         int order = 0;
         for (SourceManifest.Heading heading : document.headings()) {
            SourceManifest.Section section = sectionAt(document.sections(), heading.line());
            Map<String, Object> fact = new LinkedHashMap<>();
            fact.put("kind", "heading");
            fact.put("line", heading.line());
            fact.put("sectionId", section == null ? null : section.sectionId());
            fact.put("level", heading.level());
            fact.put("text", heading.text());
            facts.add(new ObservedFact(heading.line(), order++, fact));
         }
         for (EvidenceReference reference : document.evidence()) {
            SourceManifest.Section section = sectionAt(document.sections(), reference.line());
            Map<String, Object> fact = new LinkedHashMap<>();
            fact.put("kind", "image-link");
            fact.put("line", reference.line());
            fact.put("sectionId", section == null ? null : section.sectionId());
            fact.put("evidenceId", reference.evidenceId());
            fact.put("target", reference.reference());
            fact.put("altText", reference.altText());
            fact.put("section", reference.section());
            facts.add(new ObservedFact(reference.line(), order++, fact));
         }
         facts.sort((left, right) -> {
            int byLine = Integer.compare(left.line(), right.line());
            return byLine != 0 ? byLine : Integer.compare(left.order(), right.order());
         });
         List<Map<String, Object>> observedFacts = new ArrayList<>();
         for (ObservedFact fact : facts) {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("factId", String.format(Locale.ROOT, "OBS-%03d", factCounter++));
            value.putAll(fact.value());
            observedFacts.add(value);
         }
         Map<String, Object> entry = new LinkedHashMap<>();
         entry.put("path", document.path());
         entry.put("sha256", document.sha256());
         entry.put("observedFacts", observedFacts);
         entry.put("interpretations", List.of());
         entry.put("imageRegions", List.of());
         documents.add(entry);
      }
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("schema", OBSERVATIONS_SCHEMA);
      map.put("flowId", workspace.flowId());
      map.put("documents", documents);
      return map;
   }

   private Map<String, Object> pageMatrix(List<MarkdownEvidenceParser.ParsedDocument> parsed,
                                          List<EvidenceReference> evidence) {
      int pageCounter = 1;
      int rootCounter = 1;
      int variantCounter = 1;
      int testPointCounter = 1;
      List<Map<String, Object>> pages = new ArrayList<>();
      for (MarkdownEvidenceParser.ParsedDocument document : parsed) {
         List<SourceManifest.Heading> levelTwo = document.headings().stream()
            .filter(heading -> heading.level() == 2)
            .toList();
         List<SourceManifest.Heading> pageHeadings = levelTwo.isEmpty()
            ? document.headings().stream().filter(heading -> heading.level() == 1).toList()
            : levelTwo;
         for (SourceManifest.Heading heading : pageHeadings) {
            int headingIndex = document.headings().indexOf(heading);
            int endLine = pageEndLine(document.headings(), headingIndex, document.totalLines());
            SourceManifest.Section section = sectionAt(document.sections(), heading.line());
            List<EvidenceReference> sectionEvidence = evidence.stream()
               .filter(reference -> reference.sourceDocument().equals(document.path()))
               .filter(reference -> reference.line() >= heading.line()
                  && reference.line() <= endLine)
               .toList();

            Map<String, Object> page = new LinkedHashMap<>();
            page.put("pageId", String.format(Locale.ROOT, "PAGE-%03d", pageCounter++));
            page.put("rootId", String.format(Locale.ROOT, "ROOT-%03d", rootCounter++));
            page.put("source", document.path());
            page.put("sourceLine", heading.line());
            page.put("title", heading.text());
            page.put("sectionId", section == null ? null : section.sectionId());
            page.put("variants", variants(variantCounter, testPointCounter, document, heading,
               sectionEvidence));
            variantCounter += PAGE_VARIANT_STATES.size();
            testPointCounter++;
            pages.add(page);
         }
      }
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("schema", PrototypePageMatrixValidator.SCHEMA);
      map.put("flowId", workspace.flowId());
      map.put("pages", pages);
      return map;
   }

   private List<Map<String, Object>> variants(int firstVariant, int testPoint,
                                              MarkdownEvidenceParser.ParsedDocument document,
                                              SourceManifest.Heading heading,
                                              List<EvidenceReference> sectionEvidence) {
      List<Map<String, Object>> variants = new ArrayList<>();
      int variantCounter = firstVariant;
      Map<String, Object> visual = new LinkedHashMap<>();
      visual.put("visibleText", List.of(heading.text()));
      visual.put("layout", List.of());
      visual.put("controls", List.of());
      visual.put("visibleStates", List.of("default"));
      visual.put("evidenceIds", sectionEvidence.stream()
         .map(EvidenceReference::evidenceId).toList());

      Map<String, Object> structure = new LinkedHashMap<>();
      structure.put("navigation", List.of());
      structure.put("interactions", List.of());
      structure.put("dataRules", List.of());

      List<Map<String, Object>> gaps = new ArrayList<>();
      for (EvidenceReference reference : sectionEvidence) {
         if (reference.state().isGap()) {
            Map<String, Object> gap = new LinkedHashMap<>();
            gap.put("evidenceId", reference.evidenceId());
            gap.put("kind", reference.state().wire());
            gap.put("line", reference.line());
            gap.put("section", reference.section());
            gaps.add(gap);
         }
      }

      Map<String, Object> defaultVariant = new LinkedHashMap<>();
      defaultVariant.put("variantId", String.format(Locale.ROOT, "VARIANT-%03d", variantCounter++));
      defaultVariant.put("state", "default");
      defaultVariant.put("applicable", true);
      defaultVariant.put("source", document.path());
      defaultVariant.put("sourceLine", heading.line());
      defaultVariant.put("visual", visual);
      defaultVariant.put("structure", structure);
      defaultVariant.put("testPointIds", List.of(String.format(Locale.ROOT, "TP-%03d", testPoint)));
      defaultVariant.put("caseIds", List.of());
      defaultVariant.put("gaps", gaps);
      variants.add(defaultVariant);

      for (String state : PAGE_VARIANT_STATES) {
         if ("default".equals(state)) {
            continue;
         }
         Map<String, Object> variant = new LinkedHashMap<>();
         variant.put("variantId", String.format(Locale.ROOT, "VARIANT-%03d", variantCounter++));
         variant.put("state", state);
         variant.put("applicable", false);
         variant.put("reason", "not declared in the source document");
         variant.put("source", document.path());
         variant.put("sourceLine", heading.line());
         variants.add(variant);
      }
      return variants;
   }

   private static final List<String> PAGE_VARIANT_STATES = List.of(
      "default", "empty", "loading", "error", "disabled", "permission");

   private static int pageEndLine(List<SourceManifest.Heading> headings, int headingIndex,
                                  int totalLines) {
      SourceManifest.Heading heading = headings.get(headingIndex);
      for (int index = headingIndex + 1; index < headings.size(); index++) {
         if (headings.get(index).level() <= heading.level()) {
            return headings.get(index).line() - 1;
         }
      }
      return totalLines;
   }

   private static SourceManifest.Section sectionAt(List<SourceManifest.Section> sections, int line) {
      for (SourceManifest.Section section : sections) {
         if (line >= section.line() && line <= section.endLine()) {
            return section;
         }
      }
      return null;
   }

   private String displayPath(Path path) {
      Path absolute = path.toAbsolutePath().normalize();
      if (absolute.startsWith(workspace.projectRoot())) {
         return MarkdownEvidenceParser.relativePath(workspace.projectRoot(), absolute);
      }
      return absolute.toString();
   }

   private static byte[] jsonBytes(Map<String, Object> map) {
      String json = Json.of(map).toStringPretty() + "\n";
      return json.getBytes(StandardCharsets.UTF_8);
   }

   private record ObservedFact(int line, int order, Map<String, Object> value) {
   }
}
