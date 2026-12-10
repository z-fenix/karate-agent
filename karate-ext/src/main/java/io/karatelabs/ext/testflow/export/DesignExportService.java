package io.karatelabs.ext.testflow.export;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.AtomicFileWriter;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactIO;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.AuditRequest;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.TraceLink;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import io.karatelabs.ext.testflow.design.CaseAudit;
import io.karatelabs.ext.testflow.design.CaseAuditService;
import io.karatelabs.ext.testflow.design.CaseGrouper;
import io.karatelabs.ext.testflow.design.CaseRevisionService;
import io.karatelabs.ext.testflow.design.DesignBinding;
import io.karatelabs.ext.testflow.design.GroupedCases;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Offline design-report export over one verified, current Design attempt.
 *
 * <p>The export is one set: JSON, Markdown, static HTML, the eight-column XLSX workbook, the
 * XMind Markdown outline (optionally OPML) and the transactional {@code .xmind}/{@code .mm}/HTML
 * mind maps. Every artifact is rendered into a confined staging directory, parsed/validated and
 * size-preflighted before any final path is touched. Final publication backs up the complete
 * known set, writes only after preflight, verifies bytes and restores the previous bytes on any
 * later-format failure. A failure never returns a partial success list and never creates a formal
 * run or execution evidence.</p>
 */
public final class DesignExportService {

   public static final String SCHEMA = "karate-test-flow-design-report/v1";

   static final String JSON_FILE = "design-report.json";
   static final String MARKDOWN_FILE = "design-report.md";
   static final String HTML_FILE = "test-cases.html";
   static final String XLSX_FILE = "test-cases.xlsx";
   static final String OUTLINE_FILE = "xmind-outline.md";
   static final String OPML_FILE = "xmind-outline.opml";
   static final String XMIND_FILE = "mindmap.xmind";
   static final String FREEMIND_FILE = "mindmap.mm";
   static final String MINDMAP_HTML_FILE = "mindmap.html";

   private static final List<String> KNOWN_FILES = List.of(
      JSON_FILE, MARKDOWN_FILE, HTML_FILE, XLSX_FILE, OUTLINE_FILE, OPML_FILE,
      XMIND_FILE, FREEMIND_FILE, MINDMAP_HTML_FILE);

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private final ArtifactLimits limits;
   private final ExportRedactor redaction;

   public DesignExportService() {
      this(ArtifactLimits.defaults());
   }

   DesignExportService(ArtifactLimits limits) {
      this(limits,java.util.function.UnaryOperator.identity());
   }

   public DesignExportService(ArtifactLimits limits, java.util.function.UnaryOperator<String> redactor) {
      this.limits = Objects.requireNonNull(limits,"limits");
      this.redaction = new ExportRedactor(redactor);
   }

   public List<ArtifactRef> export(DesignExportRequest request) {
      Objects.requireNonNull(request, "request");
      Workspace workspace = request.workspace();
      ApprovalRecord approval = request.approval();

      verifyRequirements(workspace, approval);
      DesignBinding binding = DesignBinding.read(workspace);
      if (!workspace.flowId().equals(binding.flowId())) {
         throw new IllegalStateException("the design binding belongs to another flow");
      }
      if (!binding.matches(approval)) {
         throw new IllegalStateException(
            "the current design binding does not belong to the supplied R approval");
      }

      byte[] canonicalBytes = readCanonicalBytes(workspace);
      if (!Sha256.a(canonicalBytes).equals(binding.canonicalSha256())) {
         throw new IllegalStateException(
            "canonical cases do not match the current design binding; refusing to export");
      }
      JsonNode canonical = parseCanonical(canonicalBytes);
      List<ValidationIssue> issues = new CanonicalCaseValidator().validate(canonical);
      if (!issues.isEmpty()) {
         throw new IllegalStateException(
            "canonical cases violate the contract: " + summarize(issues));
      }
      if (!CaseRevisionService.definitionDigest(canonical)
         .equals(binding.canonicalDefinitionDigest())) {
         throw new IllegalStateException(
            "canonical definition digest does not match the current design binding");
      }
      List<CanonicalCase> cases = new CanonicalCaseValidator().read(canonical);
      CaseAudit audit = verifyAudit(workspace);
      GroupedCases grouped = new CaseGrouper().group(canonical);

      @SuppressWarnings("unchecked")
      Map<String, Object> payload = (Map<String, Object>) redactValue(payload(request, binding, canonical, cases, grouped, audit));
      List<ExportManifest.SourceSnapshot> sources = new ArrayList<>(exportSources(workspace, approval));
      for (Object item : list(payload.get("evidenceLinks"))) {
         Map<String,Object> link = map(item);
         if (Boolean.TRUE.equals(link.get("safe"))) sources.add(ExportPublisher.snapshot(
            workspace.projectRoot(), string(link.get("sourceId")), limits));
      }
      sources = List.copyOf(sources);
      ExportIntegrityValidator.requireValid(new ExportManifest(workspace.root(), workspace.projectRoot(),
         request.outputPath(), sources, List.of(), List.of(), List.of(), limits));
      Map<String, byte[]> planned = renderArtifacts(request, payload, grouped, sources);
      return publish(request, planned, sources);
   }

   public static List<String> expectedFileNames(DesignExportRequest request) {
      Objects.requireNonNull(request, "request");
      List<String> names = new ArrayList<>();
      if (request.includes(DesignExportRequest.Format.JSON)) {
         names.add(JSON_FILE);
      }
      if (request.includes(DesignExportRequest.Format.MARKDOWN)) {
         names.add(MARKDOWN_FILE);
      }
      if (request.includes(DesignExportRequest.Format.HTML)) {
         names.add(HTML_FILE);
      }
      if (request.includes(DesignExportRequest.Format.XLSX)) {
         names.add(XLSX_FILE);
      }
      if (request.includes(DesignExportRequest.Format.OUTLINE)) {
         names.add(OUTLINE_FILE);
      }
      if (request.includes(DesignExportRequest.Format.OPML)) {
         names.add(OPML_FILE);
      }
      if (request.includes(DesignExportRequest.Format.MINDMAP)) {
         names.add(XMIND_FILE);
         names.add(FREEMIND_FILE);
         names.add(MINDMAP_HTML_FILE);
      }
      return List.copyOf(names);
   }

   /**
    * Durable flow-data projection of one successful export set. Callers persist this only after
    * every artifact and validation succeeded.
    */
   public static Map<String, Object> exportState(DesignExportRequest request,
                                                 DesignBinding binding, CaseAudit audit,
                                                 List<ArtifactRef> artifacts) {
      Map<String, Object> data = new LinkedHashMap<>();
      data.put("outputDir", request.outputDir());
      data.put("formats", request.formats().stream()
         .map(DesignExportRequest.Format::name).sorted().toList());
      data.put("attemptId", binding.attemptId());
      data.put("requirementsApprovalId", binding.requirementsApprovalId());
      data.put("requirementsDigest", binding.requirementsDigest());
      data.put("canonicalSha256", binding.canonicalSha256());
      data.put("auditId", audit.auditId());
      data.put("auditDigest", audit.digest());
      data.put("admission", audit.admission());
      List<Map<String, Object>> rows = new ArrayList<>();
      for (ArtifactRef artifact : artifacts) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("path", artifact.path());
         row.put("sha256", artifact.sha256());
         row.put("size", artifact.size());
         rows.add(row);
      }
      data.put("artifacts", rows);
      return data;
   }

   /**
    * Rechecks published artifact bytes without writing anything. The T handoff uses this so a
    * missing or tampered report set can never be consumed as the current successful attempt.
    */
   public static void verifyArtifacts(Workspace workspace, List<ArtifactRef> artifacts) {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(artifacts, "artifacts");
      if (artifacts.isEmpty()) {
         throw new IllegalStateException("the current design export set is empty");
      }
      for (ArtifactRef artifact : artifacts) {
         Path path = workspace.resolve(artifact.path());
         if (Files.isSymbolicLink(path)
            || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException(
               "a current design artifact is missing or not a regular file: " + path);
         }
         byte[] bytes;
         try {
            bytes = ArtifactIO.readChecked(workspace.root(), path, ArtifactLimits.defaults().maxStageOutputBytes());
         } catch (IOException e) {
            throw new UncheckedIOException("cannot read a current design artifact: " + path, e);
         }
         if (bytes.length != artifact.size() || !Sha256.a(bytes).equals(artifact.sha256())) {
            throw new IllegalStateException(
               "a current design artifact was tampered with: " + path);
         }
      }
   }

   private void verifyRequirements(Workspace workspace, ApprovalRecord approval) {
      ApprovalService approvals = new ApprovalService(workspace);
      ApprovalRecord persisted = approvals.requirementsApproval(workspace.flowId());
      if (persisted == null || !persisted.equals(approval)) {
         throw new IllegalStateException(
            "the supplied R approval does not belong to this flow workspace");
      }
      try {
         if (!approvals.isCurrent(approval)) {
            throw new IllegalStateException(
               "the R approval is stale; the design report cannot be exported");
         }
      } catch (IllegalStateException e) {
         throw e;
      } catch (RuntimeException e) {
         throw new IllegalStateException(
            "R approval currency could not be verified; refusing to export", e);
      }
   }

   private byte[] readCanonicalBytes(Workspace workspace) {
      Path path = workspace.resolve("design/canonical-cases.json");
      if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw new IllegalStateException(
            "canonical cases are missing or not a regular file: " + path);
      }
      try {
         long size = Files.size(path);
         if (size <= 0 || size > limits.maxStageOutputBytes()) {
            throw new IllegalStateException(
               "canonical cases are outside the accepted size range: " + size);
         }
         return ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, limits.maxStageOutputBytes());
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read canonical cases: " + path, e);
      }
   }

   private JsonNode parseCanonical(byte[] bytes) {
      try {
         JsonNode document = MAPPER.readTree(bytes);
         if (document == null || !document.isObject()) {
            throw new IllegalStateException("canonical cases must be a JSON object");
         }
         return document;
      } catch (IllegalStateException e) {
         throw e;
      } catch (RuntimeException e) {
         throw new IllegalStateException("canonical cases are not valid JSON", e);
      }
   }

   /**
    * The persisted audit must be the deterministic audit of the current canonical cases and R
    * approval. A missing, previous-attempt or tampered audit fails closed instead of being
    * silently replaced by a new conclusion that the reviewer did not see.
    */
   private CaseAudit verifyAudit(Workspace workspace) {
      Path path = workspace.resolve("design/case-audit.json");
      if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw new IllegalStateException(
            "the current case audit is missing or not a regular file: " + path);
      }
      CaseAudit persisted;
      try {
         Object parsed = io.karatelabs.ext.testflow.core.InputBudget.parseJson(
            ArtifactIO.readChecked(workspace.root(), path, limits.maxStageOutputBytes()), limits);
         if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalStateException("the case audit must be a JSON object");
         }
         Map<String, Object> values = new LinkedHashMap<>();
         map.forEach((key, value) -> values.put(String.valueOf(key), value));
         persisted = CaseAudit.from(values);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the case audit: " + path, e);
      }
      if (!workspace.flowId().equals(persisted.flowId())) {
         throw new IllegalStateException("the case audit belongs to another flow");
      }
      if (!persisted.admissible()) {
         throw new IllegalStateException(
            "only an admissible audit may publish a design report, not " + persisted.admission());
      }
      CaseAudit fresh = new CaseAuditService().audit(AuditRequest.of(workspace, false));
      if (!fresh.equals(persisted)) {
         throw new IllegalStateException(
            "the persisted case audit is stale or tampered; refusing to consume it");
      }
      return persisted;
   }

   // ---- portable payload ----

   private Map<String, Object> payload(DesignExportRequest request, DesignBinding binding,
                                       JsonNode canonical, List<CanonicalCase> cases,
                                       GroupedCases grouped, CaseAudit audit) {
      Workspace workspace = request.workspace();
      Map<String, Object> payload = new LinkedHashMap<>();
      payload.put("schema", SCHEMA);
      payload.put("flowId", workspace.flowId());
      Map<String, Object> requirements = new LinkedHashMap<>();
      requirements.put("approvalId", binding.requirementsApprovalId());
      requirements.put("digest", binding.requirementsDigest());
      requirements.put("kind", request.approval().kind());
      payload.put("requirements", requirements);

      Map<String, Object> design = new LinkedHashMap<>();
      design.put("attemptId", binding.attemptId());
      design.put("canonicalSha256", binding.canonicalSha256());
      design.put("canonicalDefinitionDigest", binding.canonicalDefinitionDigest());
      design.put("evidenceLevel", text(canonical.get("evidenceLevel")));
      payload.put("design", design);

      Map<String, Object> counts = new LinkedHashMap<>();
      counts.put("formal", grouped.uniqueFormalCount());
      counts.put("candidate", grouped.uniqueCandidateCount());
      counts.put("unique", cases.size());
      counts.put("analysis", grouped.analysis().size());
      payload.put("counts", counts);

      payload.put("sourceHashes", sourceHashes(workspace));
      payload.put("evidenceLinks", evidenceLinks(request, cases));
      payload.put("cases", caseRows(cases));
      payload.put("candidateGaps", candidateGaps(cases));
      payload.put("analysis", analysisRows(grouped.analysis()));
      payload.put("views", viewRows(grouped.views()));
      payload.put("audit", auditRow(audit));
      Map<String, Object> execution = new LinkedHashMap<>();
      execution.put("performed", false);
      execution.put("formalRunCreated", false);
      execution.put("evidence", List.of());
      payload.put("execution", execution);
      return payload;
   }

   private List<Map<String, Object>> sourceHashes(Workspace workspace) {
      Path path = workspace.resolve("source/source-manifest.json");
      if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) {
         return List.of();
      }
      JsonNode manifest;
      try {
         manifest = MAPPER.readTree(ArtifactIO.readChecked(workspace.root(), path, limits.maxStageOutputBytes()));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the source manifest: " + path, e);
      } catch (RuntimeException e) {
         throw new IllegalStateException("the source manifest is not valid JSON", e);
      }
      List<Map<String, Object>> rows = new ArrayList<>();
      addSourceRows(rows, manifest.get("documents"));
      addSourceRows(rows, manifest.get("auxiliaryInputs"));
      return List.copyOf(rows);
   }

   private void addSourceRows(List<Map<String, Object>> rows, JsonNode array) {
      if (array == null || !array.isArray()) {
         return;
      }
      for (JsonNode node : array) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("path", text(node.get("path")));
         row.put("sha256", text(node.get("sha256")));
         row.put("size", node.path("size").asLong());
         rows.add(row);
      }
   }

   private List<Map<String, Object>> evidenceLinks(DesignExportRequest request,
                                                   List<CanonicalCase> cases) {
      Path reportDir = request.outputPath().toAbsolutePath().normalize();
      Path projectRoot = request.workspace().projectRoot();
      Set<String> seen = new LinkedHashSet<>();
      List<Map<String, Object>> links = new ArrayList<>();
      for (CanonicalCase value : cases) {
         Object raw = value.metadata().get("sourceCitations");
         if (!(raw instanceof List<?> citations)) {
            continue;
         }
         for (Object element : citations) {
            if (!(element instanceof Map<?, ?> citation)) {
               continue;
            }
            String sourceId = string(citation.get("sourceId"));
            String version = string(citation.get("version"));
            String section = string(citation.get("section"));
            String changeId = string(citation.get("changeId"));
            String key = sourceId + "\u0000" + version + "\u0000" + section + "\u0000" + changeId;
            if (!seen.add(key)) {
               continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("sourceId", sourceId);
            row.put("version", version);
            row.put("section", section);
            row.put("changeId", changeId);
            row.put("effective", Boolean.TRUE.equals(citation.get("effective")));
            String href = relativeHref(reportDir, projectRoot, sourceId);
            row.put("safe", href != null);
            row.put("href", href == null ? "" : href);
            links.add(row);
         }
      }
      return List.copyOf(links);
   }

   private String relativeHref(Path reportDir, Path projectRoot, String sourceId) {
      if (sourceId.isBlank() || !safeSourcePath(sourceId)) {
         return null;
      }
      try {
         Path target = Path.of(sourceId);
         if (!target.isAbsolute()) {
            target = projectRoot.resolve(sourceId);
         }
         String relative = reportDir.relativize(target.toAbsolutePath().normalize()).toString().replace('\\','/');
         byte[] bytes = io.karatelabs.ext.testflow.core.ArtifactIO.read(projectRoot, target, limits.maxStageOutputBytes());
         ArtifactRef ref = new ArtifactRef(relative, Sha256.a(bytes), bytes.length);
         ExportManifest manifest = new ExportManifest(reportDir, projectRoot, reportDir,
            List.of(), List.of(), List.of(ref), List.of(), limits);
         if (!new EvidenceLinkValidator().validate(ref, manifest).isEmpty()) return null;
         return encodeHref(relative);
      } catch (RuntimeException e) {
         return null;
      }
   }

   /**
    * Rejects URL schemes, absolute paths, file/classpath references, control characters, Windows
    * separators and traversal segments. The caller renders only a confined relative link.
    */
   private static boolean safeSourcePath(String sourceId) {
      if (sourceId.startsWith("/") || sourceId.startsWith("\\")
         || sourceId.startsWith("file:") || sourceId.startsWith("classpath:")
         || sourceId.contains("\\")
         || sourceId.contains("%")
         || sourceId.matches("^[A-Za-z][A-Za-z0-9+.-]*:.*")
         || sourceId.chars().anyMatch(Character::isISOControl)) {
         return false;
      }
      try {
         Path path = Path.of(sourceId);
         if (path.isAbsolute()) {
            return false;
         }
         for (Path segment : path) {
            if ("..".equals(segment.toString())) {
               return false;
            }
         }
         return true;
      } catch (RuntimeException e) {
         return false;
      }
   }

   /** Percent-encodes Markdown-link metacharacters without changing the confined relative path. */
   private static String encodeHref(String href) {
      StringBuilder encoded = new StringBuilder(href.length() + 8);
      for (int index = 0; index < href.length(); index++) {
         char ch = href.charAt(index);
         switch (ch) {
            case ' ' -> encoded.append("%20");
            case '(' -> encoded.append("%28");
            case ')' -> encoded.append("%29");
            case '|' -> encoded.append("%7C");
            case '<' -> encoded.append("%3C");
            case '>' -> encoded.append("%3E");
            case '"' -> encoded.append("%22");
            case '`' -> encoded.append("%60");
            default -> encoded.append(ch);
         }
      }
      return encoded.toString();
   }

   private List<Map<String, Object>> caseRows(List<CanonicalCase> cases) {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (CanonicalCase value : cases) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("caseId", value.caseId());
         row.put("module", value.module());
         row.put("title", value.title());
         row.put("preconditions", value.preconditions());
         row.put("steps", value.steps());
         row.put("expectedResult", value.expectedResult());
         row.put("priority", value.priority());
         row.put("executionResult", value.executionResult());
         row.put("caseSet", value.caseSet());
         if (value.gap() != null) {
            row.put("gap", value.gap());
         }
         row.put("metadata", value.metadata());
         row.put("traceability", TraceLink.forCase(value).stream().map(TraceLink::toMap).toList());
         rows.add(row);
      }
      return List.copyOf(rows);
   }

   private List<Map<String, Object>> candidateGaps(List<CanonicalCase> cases) {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (CanonicalCase value : cases) {
         if (!value.candidate()) {
            continue;
         }
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("caseId", value.caseId());
         row.put("module", value.module());
         row.put("title", value.title());
         row.put("gap", value.gap());
         rows.add(row);
      }
      return List.copyOf(rows);
   }

   private List<Map<String, Object>> analysisRows(List<JsonNode> analysis) {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (JsonNode node : analysis) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("sheet", text(node.get("sheet")));
         row.put("row", node.path("row").asInt());
         row.put("column", text(node.get("column")));
         row.put("value", text(node.get("value")));
         rows.add(row);
      }
      return List.copyOf(rows);
   }

   private List<Map<String, Object>> viewRows(List<GroupedCases.SuiteView> views) {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (GroupedCases.SuiteView view : views) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("name", view.name());
         row.put("kind", view.kind());
         row.put("caseIds", view.caseIds());
         row.put("formalCaseIds", view.formalCaseIds());
         row.put("candidateCaseIds", view.candidateCaseIds());
         row.put("selectionReasons", view.selectionReasons());
         rows.add(row);
      }
      return List.copyOf(rows);
   }

   private Map<String, Object> auditRow(CaseAudit audit) {
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("auditId", audit.auditId());
      row.put("digest", audit.digest());
      row.put("admission", audit.admission());
      List<Map<String, Object>> findings = new ArrayList<>();
      for (CaseAudit.Finding finding : audit.findings()) {
         findings.add(finding.toMap());
      }
      row.put("findings", List.copyOf(findings));
      row.put("nonBlockingFindingIds", audit.nonBlockingFindingIds());
      row.put("semanticEvaluationStatus", audit.semanticEvaluation().status());
      row.put("semanticEvaluationReason", audit.semanticEvaluation().reason());
      return row;
   }

   // ---- rendering and publication ----

   private Map<String, byte[]> renderArtifacts(DesignExportRequest request,
                                               Map<String, Object> payload,
                                               GroupedCases grouped,
                                               List<ExportManifest.SourceSnapshot> sources) {
      Workspace workspace = request.workspace();
      Path reports = workspace.resolve("reports");
      Path staging = reports.resolve(".design-export-" + UUID.randomUUID());
      Map<String, byte[]> planned = new LinkedHashMap<>();
      try {
         Files.createDirectories(reports);
         Files.createDirectory(staging);
         if (request.includes(DesignExportRequest.Format.JSON)) {
            planned.put(JSON_FILE, json(payload));
         }
         if (request.includes(DesignExportRequest.Format.MARKDOWN)) {
            planned.put(MARKDOWN_FILE, markdown(payload).getBytes(StandardCharsets.UTF_8));
         }
         if (request.includes(DesignExportRequest.Format.HTML)) {
            planned.put(HTML_FILE, StaticHtmlWriter.render(payload));
         }
         if (request.includes(DesignExportRequest.Format.XLSX)) {
            new TestCaseXlsxExporter(limits).write(redaction.presentation(grouped, GroupedCases.class), staging);
            planned.put(XLSX_FILE, read(staging.resolve(XLSX_FILE)));
         }
         if (request.includes(DesignExportRequest.Format.OUTLINE)
            || request.includes(DesignExportRequest.Format.OPML)) {
            var outline = XmindOutlineExporter.outlineOf(grouped);
            new XmindOutlineExporter(limits).write(redaction.presentation(outline,
               XmindOutlineExporter.Outline.class), staging,
               request.includes(DesignExportRequest.Format.OPML));
            planned.put(OUTLINE_FILE, read(staging.resolve(OUTLINE_FILE)));
            if (request.includes(DesignExportRequest.Format.OPML)) {
               planned.put(OPML_FILE, read(staging.resolve(OPML_FILE)));
            }
         }
         if (request.includes(DesignExportRequest.Format.MINDMAP)) {
            new MindMapExporter(limits, redaction::text).write(grouped, staging, Map.of(),
               sources.stream().filter(source -> source.root().equals(workspace.projectRoot())).toList());
            planned.put(XMIND_FILE, read(staging.resolve(XMIND_FILE)));
            planned.put(FREEMIND_FILE, read(staging.resolve(FREEMIND_FILE)));
            planned.put(MINDMAP_HTML_FILE, read(staging.resolve(MINDMAP_HTML_FILE)));
         }
         preflight(planned);
         return planned;
      } catch (IOException e) {
         throw new IllegalStateException("design export staging failed: " + message(e), e);
      } catch (RuntimeException e) {
         throw new IllegalStateException(
            "design export could not render a complete artifact set: " + message(e), e);
      } finally {
         deleteRecursively(staging);
      }
   }

   private byte[] json(Map<String, Object> payload) {
      try {
         return (MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(payload) + "\n")
            .getBytes(StandardCharsets.UTF_8);
      } catch (RuntimeException e) {
         throw new IllegalStateException("cannot render the design report JSON", e);
      }
   }

   private void preflight(Map<String, byte[]> planned) {
      if (planned.isEmpty()) {
         throw new IllegalStateException("no design export artifact was requested or rendered");
      }
      if (planned.size() > limits.maxFiles()) {
         throw new IllegalStateException("the design export set exceeds the file-count limit");
      }
      for (Map.Entry<String, byte[]> entry : planned.entrySet()) {
         String name = entry.getKey();
         byte[] bytes = entry.getValue();
         if (bytes == null || bytes.length == 0) {
            throw new IllegalStateException("rendered artifact is empty: " + name);
         }
         long max = XLSX_FILE.equals(name)
            ? limits.maxWorkbookBytes() : limits.maxStageOutputBytes();
         if (bytes.length > max) {
            throw new IllegalStateException("rendered artifact exceeds the size limit: "
               + name + " (" + bytes.length + " > " + max + ")");
         }
      }
   }

   private List<ExportManifest.SourceSnapshot> exportSources(Workspace workspace, ApprovalRecord approval) {
      List<ExportManifest.SourceSnapshot> sources = new ArrayList<>();
      for (String relative : List.of("design/canonical-cases.json", DesignBinding.PATH,
            "design/case-audit.json", "source/source-manifest.json")) {
         sources.add(ExportPublisher.snapshot(workspace.root(), relative, limits));
      }
      sources.add(new ExportManifest.SourceSnapshot(workspace.root(), approval.snapshot()));
      for (Map<String, Object> row : sourceHashes(workspace)) {
         sources.add(new ExportManifest.SourceSnapshot(workspace.projectRoot(), new ArtifactRef(
            string(row.get("path")), string(row.get("sha256")), ((Number) row.get("size")).longValue())));
      }
      return List.copyOf(sources);
   }

   private List<ArtifactRef> publish(DesignExportRequest request, Map<String, byte[]> planned,
                                    List<ExportManifest.SourceSnapshot> sources) {
      Path workspaceRoot = request.workspace().root().toAbsolutePath().normalize();
      Path directory = request.outputPath();
      if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
         && !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
         throw new IllegalStateException("design export target is not a directory: " + directory);
      }
      if (Files.isSymbolicLink(directory)) {
         throw new IllegalStateException("refusing to publish through a symbolic-link directory");
      }
      try {
         Files.createDirectories(directory);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot create the design export directory", e);
      }

      Map<String, byte[]> backups = new LinkedHashMap<>();
      Set<String> existing = new LinkedHashSet<>();
      for (String name : KNOWN_FILES) {
         Path target = directory.resolve(name);
         if (Files.isSymbolicLink(target)) {
            throw new IllegalStateException("refusing to publish through a symbolic link: " + target);
         }
         if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            existing.add(name);
            if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
               try {
                  backups.put(name, ArtifactIO.readChecked(directory, target, limits.maxStageOutputBytes()));
               } catch (IOException e) {
                  throw new UncheckedIOException(
                     "cannot back up the existing design artifact: " + target, e);
               }
            }
         }
      }

      List<ArtifactRef> artifacts = new ArrayList<>();
      try {
         ExportIntegrityValidator.requireValid(new ExportManifest(request.workspace().root(),
            request.workspace().projectRoot(), directory, sources, List.of(), List.of(), List.of(), limits));
         for (String name : KNOWN_FILES) {
            if (planned.containsKey(name)) {
               continue;
            }
            Path target = directory.resolve(name);
            if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
               Files.deleteIfExists(target);
            }
         }
         for (Map.Entry<String, byte[]> entry : planned.entrySet()) {
            Path target = directory.resolve(entry.getKey());
            try {
               AtomicFileWriter.a(target, entry.getValue());
            } catch (IOException e) {
               throw new UncheckedIOException(
                  "cannot publish design artifact: " + entry.getKey(), e);
            }
            artifacts.add(new ArtifactRef(
               workspaceRoot.relativize(target).toString().replace('\\', '/'),
               Sha256.a(entry.getValue()), entry.getValue().length));
         }
         for (int index = 0; index < artifacts.size(); index++) {
            ArtifactRef artifact = artifacts.get(index);
            Path target = request.workspace().resolve(artifact.path());
            if (Files.isSymbolicLink(target)
               || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
               throw new IllegalStateException(
                  "published design artifact is missing: " + artifact.path());
            }
            byte[] bytes = ArtifactIO.readChecked(directory, target, limits.maxStageOutputBytes());
            if (bytes.length != artifact.size()
               || !Sha256.a(bytes).equals(artifact.sha256())) {
               throw new IllegalStateException(
                  "published design artifact does not match its rendered bytes: "
                     + artifact.path());
            }
         }
         List<ExportManifest.ArchiveAttachment> attachments = new ArrayList<>();
         if (planned.containsKey(XMIND_FILE)) {
            var originals = sources.stream().filter(source -> source.root().equals(request.workspace().projectRoot())).toList();
            for (int index=0;index<originals.size();index++) attachments.add(new ExportManifest.ArchiveAttachment(
               request.outputDir() + "/" + XMIND_FILE, MindMapExporter.attachmentName(index, originals.get(index)), originals.get(index)));
         }
         ExportIntegrityValidator.requireValid(new ExportManifest(request.workspace().root(),
            request.workspace().projectRoot(), directory, sources, artifacts, List.of(),
            artifacts.stream().map(ArtifactRef::path).toList(), limits, attachments));
         return List.copyOf(artifacts);
      } catch (RuntimeException | Error failure) {
         rollback(directory, existing, backups, failure);
         throw failure;
      } catch (IOException e) {
         UncheckedIOException wrapped =
            new UncheckedIOException("design export publication failed", e);
         rollback(directory, existing, backups, wrapped);
         throw wrapped;
      }
   }

   /**
    * Restores every known final path to its exact pre-publication state. Rollback failures are
    * suppressed onto the original failure, which is always rethrown unchanged.
    */
   private void rollback(Path directory, Set<String> existing,
                         Map<String, byte[]> backups, Throwable failure) {
      for (String name : KNOWN_FILES) {
         Path target = directory.resolve(name);
         try {
            if (backups.containsKey(name)) {
               AtomicFileWriter.a(target, backups.get(name));
            } else if (!existing.contains(name)
               && Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
               Files.deleteIfExists(target);
            }
         } catch (Throwable rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
         }
      }
   }

   private byte[] read(Path path) {
      if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw new IllegalStateException(
            "the exporter did not produce a regular artifact: " + path);
      }
      try {
         return ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, limits.maxStageOutputBytes());
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the rendered artifact: " + path, e);
      }
   }

   private void deleteRecursively(Path directory) {
      if (directory == null || !Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
         return;
      }
      try (var stream = Files.walk(directory)) {
         for (Path path : stream.sorted(java.util.Comparator.reverseOrder()).toList()) {
            Files.deleteIfExists(path);
         }
      } catch (IOException | RuntimeException ignored) {
         // Staging is private and never published; cleanup failure must not mask a real error.
      }
   }

   // ---- Markdown ----

   private String markdown(Map<String, Object> payload) {
      Map<String, Object> requirements = map(payload.get("requirements"));
      Map<String, Object> design = map(payload.get("design"));
      Map<String, Object> counts = map(payload.get("counts"));
      Map<String, Object> audit = map(payload.get("audit"));
      StringBuilder out = new StringBuilder();
      out.append("# 测试设计报告\n\n");
      out.append("> 离线静态设计报告：只展示已批准的当前 R 与本次 canonical 设计结果，")
         .append("不包含正式执行证据，不构成执行授权，也不会自动批准或执行任何用例。")
         .append("语义正确性评估为 NOT_RUN/EVALUATION_UNAVAILABLE。\n\n");
      out.append("- 流程: `").append(markdownSafeCode(text(payload.get("flowId"))))
         .append("`\n");
      out.append("- R 审批: `").append(markdownSafeCode(text(requirements.get("approvalId"))))
         .append("` (`").append(markdownSafeCode(text(requirements.get("digest"))))
         .append("`)\n");
      out.append("- 设计尝试: `")
         .append(markdownSafeCode(text(design.get("attemptId")))).append("`\n");
      out.append("- 证据等级: ").append(md(text(design.get("evidenceLevel")))).append('\n');
      out.append("- Canonical SHA-256: `")
         .append(markdownSafeCode(text(design.get("canonicalSha256")))).append("`\n");
      out.append("- 定义摘要: `")
         .append(markdownSafeCode(text(design.get("canonicalDefinitionDigest")))).append("`\n");
      out.append("- 计数: 正式 ").append(text(counts.get("formal")))
         .append("，候选（未批准） ").append(text(counts.get("candidate")))
         .append("，分析行 ").append(text(counts.get("analysis"))).append('\n');
      out.append("- 审计: ").append(md(text(audit.get("admission"))))
         .append(" (`").append(markdownSafeCode(text(audit.get("auditId")))).append("`)\n");
      out.append("- 语义评估: ").append(md(text(audit.get("semanticEvaluationStatus"))))
         .append('\n');

      out.append("\n## 证据来源\n\n");
      List<?> hashes = list(payload.get("sourceHashes"));
      if (hashes.isEmpty()) {
         out.append("- 无记录\n");
      } else {
         for (Object element : hashes) {
            Map<String, Object> row = map(element);
            out.append("- `").append(markdownSafeCode(text(row.get("path"))))
               .append("` sha256=`")
               .append(markdownSafeCode(text(row.get("sha256")))).append("` size=")
               .append(text(row.get("size"))).append('\n');
         }
      }
      List<?> links = list(payload.get("evidenceLinks"));
      for (Object element : links) {
         Map<String, Object> link = map(element);
         out.append("- ").append(md(text(link.get("sourceId"))));
         String href = text(link.get("href"));
         if (Boolean.TRUE.equals(link.get("safe")) && !href.isBlank()) {
            out.append(" [link](").append(mdUrl(href)).append(')');
         } else {
            out.append(" [unsafe link omitted]");
         }
         out.append(' ').append(md(text(link.get("section"))));
         String changeId = text(link.get("changeId"));
         if (!changeId.isEmpty()) {
            out.append(" (").append(md(changeId)).append(')');
         }
         out.append('\n');
      }

      appendCases(out, list(payload.get("cases")), true);
      appendCases(out, list(payload.get("cases")), false);

      out.append("\n## 分析记录（不是用例）\n\n");
      List<?> analysis = list(payload.get("analysis"));
      if (analysis.isEmpty()) {
         out.append("- 无\n");
      } else {
         out.append("| 来源 Sheet | 来源行 | 来源列 | 值 |\n|---|---|---|---|\n");
         for (Object element : analysis) {
            Map<String, Object> row = map(element);
            out.append("| ").append(md(text(row.get("sheet"))))
               .append(" | ").append(text(row.get("row")))
               .append(" | ").append(md(text(row.get("column"))))
               .append(" | ").append(md(text(row.get("value")))).append(" |\n");
         }
      }

      out.append("\n## 套件与自动化视图\n\n");
      List<?> views = list(payload.get("views"));
      if (views.isEmpty()) {
         out.append("- 无\n");
      } else {
         for (Object element : views) {
            Map<String, Object> view = map(element);
            out.append("- **").append(md(text(view.get("name")))).append("** (")
               .append(md(text(view.get("kind")))).append("): ")
               .append(md(join(view.get("caseIds")))).append('\n');
         }
      }
      out.append("\n## 正式执行\n\n- 未执行；本报告不包含正式运行证据。\n");
      return out.toString();
   }

   private void appendCases(StringBuilder out, List<?> cases, boolean formal) {
      out.append(formal ? "\n## 正式用例\n\n" : "\n## 候选（未批准）\n\n");
      int rendered = 0;
      for (Object element : cases) {
         Map<String, Object> value = map(element);
         boolean candidate = "candidate".equals(value.get("caseSet"));
         if (candidate == formal) {
            continue;
         }
         rendered++;
         out.append("### ").append(md(text(value.get("caseId")))).append("｜")
            .append(md(text(value.get("title")))).append('\n');
         out.append("- 模块: ").append(md(text(value.get("module")))).append('\n');
         out.append("- 优先级: ").append(md(text(value.get("priority")))).append('\n');
         out.append("- 前置条件: ").append(md(text(value.get("preconditions")))).append('\n');
         out.append("- 步骤: ").append(md(text(value.get("steps")))).append('\n');
         out.append("- 预期: ").append(md(text(value.get("expectedResult")))).append('\n');
         out.append("- 执行结果（执行投影）: ")
            .append(md(text(value.get("executionResult")))).append('\n');
         if (candidate) {
            out.append("- 缺口: ").append(md(text(value.get("gap")))).append('\n');
         }
         for (Object item : list(value.get("traceability"))) {
            Map<String, Object> link = map(item);
            out.append("- 需求准则 / 测试点 / 计划断言: ")
               .append(md(text(link.get("requirementCriterion")))).append(" / ")
               .append(md(text(link.get("testPointId")))).append(" / ")
               .append(md(join(link.get("plannedAssertions")))).append('\n');
         }
         Map<String, Object> automation = map(map(value.get("metadata")).get("automation"));
         for (String key : List.of("candidate", "layer", "status", "reason",
               "script_ref", "evidence_ref")) {
            out.append("- automation.").append(key).append(": ")
               .append(md(text(automation.get(key)))).append('\n');
         }
         out.append('\n');
      }
      if (rendered == 0) {
         out.append("- 无\n\n");
      }
   }

   private static String md(String value) {
      return md(value, "\\`");
   }

   /**
    * A value placed inside a Markdown code span. Code spans do not process backslash escapes, so a
    * backtick is rendered as an HTML entity instead of being allowed to terminate the span.
    */
   static String markdownSafeCode(String value) {
      return md(value, "&#96;");
   }

   private static String md(String value, String backtick) {
      if (value == null) {
         return "";
      }
      StringBuilder out = new StringBuilder(value.length());
      for (int index = 0; index < value.length(); index++) {
         char ch = value.charAt(index);
         if (ch == '\r' || ch == '\n') {
            out.append(' ');
         } else if (!Character.isISOControl(ch)) {
            switch (ch) {
               case '\\' -> out.append("\\\\");
               case '&' -> out.append("&amp;");
               case '<' -> out.append("&lt;");
               case '>' -> out.append("&gt;");
               case '|' -> out.append("\\|");
               case '[' -> out.append("\\[");
               case ']' -> out.append("\\]");
               case '`' -> out.append(backtick);
               default -> out.append(ch);
            }
         }
      }
      return out.toString();
   }

   /** A confined relative link produced by {@link #encodeHref}; only entity-escape it. */
   private static String mdUrl(String href) {
      return href.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
   }

   private Object redactValue(Object value) {
      return redaction.value(value);
   }

   // ---- helpers ----

   private static String summarize(List<ValidationIssue> issues) {
      List<String> parts = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         String path = issue.path() == null ? "" : " at " + issue.path();
         parts.add(issue.code() + path + ": " + issue.message());
      }
      return String.join("; ", parts);
   }

   private static String join(Object value) {
      List<String> parts = new ArrayList<>();
      for (Object element : list(value)) {
         parts.add(String.valueOf(element));
      }
      return String.join(", ", parts);
   }

   private static String text(Object value) {
      return value == null ? "" : String.valueOf(value);
   }

   private static String text(JsonNode node) {
      return node == null || node.isNull() ? "" : node.asText();
   }

   private static String string(Object value) {
      return value == null ? "" : String.valueOf(value);
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> map(Object value) {
      return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
   }

   private static List<?> list(Object value) {
      return value instanceof List<?> list ? list : List.of();
   }

   private static String message(Throwable throwable) {
      String message = throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable.getClass().getSimpleName() : message;
   }
}
