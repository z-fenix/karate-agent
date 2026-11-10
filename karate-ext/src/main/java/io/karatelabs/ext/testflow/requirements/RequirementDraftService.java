package io.karatelabs.ext.testflow.requirements;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.requirements.RequirementsMarkdownParser;
import io.karatelabs.ext.testflow.clarification.ClarificationReport;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.intake.SourceManifest;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes a deterministic {@code karate-requirements/v1} draft from a clarification report.
 *
 * <p>Confirmed items become leaf requirements with stable ids, EARS acceptance criteria and an
 * explicit criticality. Source and evidence sidecars cite document lines, section ids, evidence
 * ids and every unresolved evidence gap; the writer never claims visual inspection. The real
 * {@code Requirement.lint()} runs over the generated Markdown, and the tier-3 semantic review is
 * recorded as {@code not_run} because it is model/human judgment, not an automated pass. Neither
 * is an approval, and {@code Requirement.readiness()} is never called before execution.</p>
 */
public final class RequirementDraftService {

   public static final String SOURCE_SCHEMA = "karate-test-flow-requirement-sources/v1";
   public static final String EVIDENCE_SCHEMA = "karate-test-flow-requirement-evidence/v1";
   public static final String SEMANTIC_SCHEMA = "karate-test-flow-semantic-review/v1";

   private static final Pattern EARS = Pattern.compile(".*\\b(shall|must)\\b.*",
      Pattern.CASE_INSENSITIVE);
   private static final Pattern BULLET = Pattern.compile("^[-*]\\s+");
   private static final Pattern SOURCE_LINE = Pattern.compile("^(.*?)#L(\\d+)$");
   private static final Pattern EVIDENCE_ID = Pattern.compile("EV-[A-Za-z0-9-]+");
   private static final Set<String> GAP_STATES = Set.of(
      "remote", "missing", "unsupported", "unreadable", "oversized");
   private static final List<String> SEMANTIC_CHECKS = List.of(
      "not-binary-evaluable",
      "smuggled-how",
      "underspecified",
      "task-not-goal",
      "unmeasurable-constraint");

   private final Workspace workspace;
   private final RequirementGateway gateway;

   public RequirementDraftService(Workspace workspace) {
      this(workspace, new KarateRequirementGateway());
   }

   public RequirementDraftService(Workspace workspace, RequirementGateway gateway) {
      this.workspace = Objects.requireNonNull(workspace, "workspace");
      this.gateway = Objects.requireNonNull(gateway, "gateway");
   }

   public RequirementDraft write(ClarificationReport report, SourceManifest sourceManifest) {
      Objects.requireNonNull(report, "report");
      Objects.requireNonNull(sourceManifest, "sourceManifest");
      List<Map<String, Object>> confirmedItems = confirmedItems(report);
      if (confirmedItems.isEmpty()) {
         throw new IllegalArgumentException(
            "at least one confirmed item is required before a requirements draft can be written");
      }

      String markdown = buildMarkdown(report, confirmedItems);
      Map<String, Object> snapshot = RequirementsMarkdownParser.a(markdown).a();
      copyDesignEvidence(report, snapshot);
      Map<String, Object> lint = lint(markdown);
      Map<String, Object> semanticReview = semanticReview();
      Map<String, Object> sourceLinks = sourceLinks(report, sourceManifest, confirmedItems);
      Map<String, Object> evidenceLinks = evidenceLinks(report, confirmedItems, sourceManifest);
      Map<String, Object> lintArtifact = lintArtifact(lint);

      List<ArtifactRef> artifacts = new ArrayList<>();
      artifacts.add(write("requirements/ledger.md", markdown.getBytes(StandardCharsets.UTF_8)));
      artifacts.add(write("requirements/requirements-snapshot.json", json(snapshot)));
      artifacts.add(write("requirements/source-links.json", json(sourceLinks)));
      artifacts.add(write("requirements/evidence-links.json", json(evidenceLinks)));
      artifacts.add(write("requirements/lint-report.json", json(lintArtifact)));
      artifacts.add(write("requirements/semantic-review.json", json(semanticReview)));
      return new RequirementDraft(markdown, snapshot, lint, semanticReview, artifacts);
   }

   private String buildMarkdown(ClarificationReport report, List<Map<String, Object>> confirmedItems) {
      Map<String, Object> meta = map(report.value().get("report_meta"));
      Map<String, Object> understanding = map(report.value().get("requirement_understanding"));
      String name = text(meta.get("requirement_name"), "Requirements");
      String goal = text(understanding.get("business_goal"), name);

      StringBuilder markdown = new StringBuilder();
      markdown.append("# ").append(oneLine(name)).append(" — Requirements\n\n")
         .append("## FEAT-001: ").append(oneLine(name)).append('\n')
         .append("@type=feature @criticality=high\n\n")
         .append(oneLine(goal)).append("\n\n");
      for (Map<String, Object> item : confirmedItems) {
         String clarificationId = text(item.get("id"), "C000");
         String requirementId = "REQ-" + clarificationId;
         String rawContent = text(item.get("content"), "");
         if (rawContent.isBlank()) {
            throw new IllegalArgumentException(
               "confirmed item " + clarificationId + " has empty content; a requirement cannot be hollow");
         }
         String content = oneLine(rawContent);
         markdown.append("### ").append(requirementId).append(": ").append(title(content)).append('\n')
            .append("@type=req @parent=FEAT-001 @status=draft @criticality=")
            .append(criticality(item)).append('\n')
            .append(safeBody(content)).append("\n\n")
            .append("**Acceptance:**\n")
            .append("- ").append(ears(content)).append("\n\n");
      }
      return markdown.toString();
   }

   private Map<String, Object> lint(String markdown) {
      Path temp = null;
      try {
         temp = Files.createTempFile("karate-test-flow-requirements-", ".md");
         Files.writeString(temp, markdown, StandardCharsets.UTF_8);
         Map<String, Object> result = gateway.lint(temp);
         Object summary = result.get("summary");
         if (!(summary instanceof Map<?, ?> map)) {
            throw new IllegalStateException("Requirement.lint returned no summary: " + result);
         }
         Object errors = map.get("errors");
         if (!(errors instanceof Number number)) {
            throw new IllegalStateException("Requirement.lint returned no error count: " + result);
         }
         if (number.intValue() > 0) {
            throw new IllegalStateException("generated requirements failed Requirement.lint: " + result);
         }
         return result;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot lint the generated requirements", e);
      } finally {
         if (temp != null) {
            try {
               Files.deleteIfExists(temp);
            } catch (IOException ignored) {
               // best effort: the temp file contains only generated Markdown
            }
         }
      }
   }

   private Map<String, Object> sourceLinks(ClarificationReport report, SourceManifest sourceManifest,
                                            List<Map<String, Object>> confirmedItems) {
      Map<String, Object> meta = map(report.value().get("report_meta"));
      Map<String, Object> admission = map(report.value().get("admission"));
      Map<String, Object> links = new LinkedHashMap<>();
      links.put("schema", SOURCE_SCHEMA);
      links.put("flowId", sourceManifest.flowId());
      links.put("sourceManifestSha256", Sha256.a(
         Json.of(sourceManifest.toMap()).toStringPretty()));
      Map<String, Object> clarification = new LinkedHashMap<>();
      clarification.put("digest", report.digest());
      clarification.put("admission_result", admission.get("result"));
      clarification.put("can_generate_test_cases", admission.get("can_generate_test_cases"));
      clarification.put("has_p0_blocking", admission.get("has_p0_blocking"));
      clarification.put("approval", false);
      links.put("clarification", clarification);

      List<Map<String, Object>> documents = new ArrayList<>();
      for (SourceManifest.SourceDocument document : sourceManifest.documents()) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("path", document.path());
         row.put("sha256", document.sha256());
         row.put("size", document.size());
         row.put("title", document.title());
         row.put("sections", document.sections().stream().map(SourceManifest.Section::toMap).toList());
         documents.add(row);
      }
      links.put("documents", documents);

      List<Map<String, Object>> excluded = new ArrayList<>();
      Object rawExcluded = report.value().get("excluded_items");
      if (rawExcluded instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?>) {
               Map<String, Object> row = new LinkedHashMap<>(map(element));
               excluded.add(row);
            }
         }
      }
      links.put("excluded_items", excluded);

      List<Map<String, Object>> requirements = new ArrayList<>();
      requirements.add(requirementLink("FEAT-001", null, text(meta.get("requirement_name"), ""),
         text(meta.get("source_name"), null), sourceManifest));
      for (Map<String, Object> item : confirmedItems) {
         String id = "REQ-" + text(item.get("id"), "C000");
         requirements.add(requirementLink(id, text(item.get("id"), ""),
            oneLine(text(item.get("content"), "")), text(item.get("source"), null), sourceManifest));
      }
      links.put("requirements", requirements);
      return links;
   }

   private Map<String, Object> requirementLink(String requirementId, String clarificationId,
                                                String title, String source,
                                                SourceManifest sourceManifest) {
      String sourcePath = null;
      Integer sourceLine = null;
      if (source != null) {
         Matcher lineMatcher = SOURCE_LINE.matcher(source);
         if (lineMatcher.matches()) {
            sourcePath = lineMatcher.group(1);
            sourceLine = Integer.parseInt(lineMatcher.group(2));
         } else if (sourceManifest.document(source) != null) {
            sourcePath = source;
            sourceLine = 1;
         }
      }
      Map<String, Object> link = new LinkedHashMap<>();
      link.put("requirementId", requirementId);
      link.put("clarificationId", clarificationId);
      link.put("title", title);
      link.put("source", source);
      link.put("sourceDocument", sourcePath);
      link.put("sourceLine", sourceLine);
      SourceManifest.SourceDocument document = sourcePath == null
         ? null : sourceManifest.document(sourcePath);
      SourceManifest.Section section = document == null || sourceLine == null
         ? null : sectionAt(document, sourceLine);
      link.put("sectionId", section == null ? null : section.sectionId());
      link.put("sectionTitle", section == null ? null : section.title());
      return link;
   }

   private Map<String, Object> evidenceLinks(ClarificationReport report,
                                              List<Map<String, Object>> confirmedItems,
                                              SourceManifest sourceManifest) {
      Path manifestPath = workspace.resolve("source/evidence-manifest.json");
      if (!Files.isRegularFile(manifestPath)) {
         throw new IllegalStateException("source/evidence-manifest.json is required before a "
            + "requirements draft can make evidence gaps visible: " + manifestPath);
      }
      List<Map<String, Object>> evidence = List.of();
      String manifestSha = "";
      try {
         byte[] bytes = Files.readAllBytes(manifestPath);
         manifestSha = Sha256.a(bytes);
         Object parsed = Json.of(new String(bytes, StandardCharsets.UTF_8)).value();
         if (!(parsed instanceof Map<?, ?> map) || !(map.get("evidence") instanceof List<?> list)) {
            throw new IllegalStateException(
               "source/evidence-manifest.json has no evidence array: " + manifestPath);
         }
         List<Map<String, Object>> rows = new ArrayList<>();
         for (Object element : list) {
            if (!(element instanceof Map<?, ?>)) {
               throw new IllegalStateException(
                  "source/evidence-manifest.json contains a non-object evidence row: " + manifestPath);
            }
            rows.add(evidenceRow(map(element)));
         }
         evidence = rows;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the evidence manifest: " + manifestPath, e);
      }

      List<Map<String, Object>> gaps = new ArrayList<>();
      List<String> uninspected = new ArrayList<>();
      Set<String> knownEvidenceIds = new LinkedHashSet<>();
      Set<String> gapIds = new LinkedHashSet<>();
      for (Map<String, Object> row : evidence) {
         String evidenceId = text(row.get("evidenceId"), "");
         knownEvidenceIds.add(evidenceId);
         String state = text(row.get("state"), "");
         if (GAP_STATES.contains(state)) {
            gaps.add(gapRow(row));
            gapIds.add(evidenceId);
         } else if ("pending_inspection".equals(state)) {
            uninspected.add(evidenceId);
         }
      }

      List<Map<String, Object>> requirementLinks = new ArrayList<>();
      for (Map<String, Object> item : confirmedItems) {
         String requirementId = "REQ-" + text(item.get("id"), "C000");
         String haystack = text(item.get("content"), "") + " " + text(item.get("source"), "") + " "
            + text(item.get("scope"), "") + " " + text(item.get("note"), "");
         Set<String> evidenceIds = new LinkedHashSet<>();
         Matcher matcher = EVIDENCE_ID.matcher(haystack);
         while (matcher.find()) {
            if (knownEvidenceIds.contains(matcher.group())) {
               evidenceIds.add(matcher.group());
            }
         }
         List<String> ordered = new ArrayList<>(evidenceIds);
         ordered.sort(String::compareTo);
         List<String> gapEvidenceIds = ordered.stream().filter(gapIds::contains).toList();
         Map<String, Object> link = new LinkedHashMap<>();
         link.put("requirementId", requirementId);
         link.put("evidenceIds", ordered);
         link.put("gapEvidenceIds", gapEvidenceIds);
         requirementLinks.add(link);
      }

      Map<String, Object> links = new LinkedHashMap<>();
      links.put("schema", EVIDENCE_SCHEMA);
      links.put("flowId", sourceManifest.flowId());
      links.put("evidenceManifestSha256", manifestSha);
      links.put("visualInspectionClaimed", false);
      links.put("inspectionStatus", "manifest_only_not_claimed_by_requirement_draft");
      links.put("evidence", evidence);
      links.put("gaps", gaps);
      links.put("uninspectedEvidenceIds", uninspected);
      links.put("requirements", requirementLinks);
      return links;
   }

   private static Map<String, Object> evidenceRow(Map<String, Object> raw) {
      Map<String, Object> row = new LinkedHashMap<>();
      for (String key : List.of("evidenceId", "state", "sourceDocument", "line", "section",
         "altText", "reference", "resolvedPath", "remote", "mediaType", "sha256", "size",
         "width", "height", "reason")) {
         row.put(key, raw.get(key));
      }
      return row;
   }

   private static Map<String, Object> gapRow(Map<String, Object> row) {
      Map<String, Object> gap = new LinkedHashMap<>();
      gap.put("evidenceId", row.get("evidenceId"));
      gap.put("state", row.get("state"));
      gap.put("sourceDocument", row.get("sourceDocument"));
      gap.put("line", row.get("line"));
      gap.put("section", row.get("section"));
      gap.put("resolvedPath", row.get("resolvedPath"));
      gap.put("reason", row.get("reason"));
      return gap;
   }

   private Map<String, Object> semanticReview() {
      String resource = gateway.semanticReviewResource();
      Map<String, Object> review = new LinkedHashMap<>();
      review.put("schema", SEMANTIC_SCHEMA);
      review.put("status", resource == null ? "unavailable" : "not_run");
      review.put("approval", false);
      review.put("readiness", "not_called_before_execution");
      review.put("reason", resource == null
         ? "the tier-3 semantic-review resource is unavailable; no semantic verdict was produced"
         : "tier-3 semantic review requires model/human judgment; the deterministic draft writer "
            + "records the check list without executing it");
      review.put("skillResource", RequirementGateway.SEMANTIC_REVIEW_RESOURCE);
      review.put("skillSha256", resource == null ? "" : Sha256.a(resource));
      review.put("checks", SEMANTIC_CHECKS);
      return review;
   }

   private static Map<String, Object> lintArtifact(Map<String, Object> lint) {
      Map<String, Object> artifact = new LinkedHashMap<>(lint);
      artifact.put("approval", false);
      artifact.put("readiness", "not_called_before_execution");
      return artifact;
   }

   /**
    * Copies the pre-R structured design evidence into the immutable requirements snapshot. The
    * field is optional here (older definitions remain approvable), but when present it is hashed
    * by the R digest and becomes the only evidence source TestCaseDesigner may use.
    */
   private static void copyDesignEvidence(ClarificationReport report,
                                          Map<String, Object> snapshot) {
      Map<String, Object> understanding = map(report.value().get("requirement_understanding"));
      Object evidence = understanding.get("design_evidence");
      if (evidence != null) {
         snapshot.put("designEvidence", deepCopy(evidence));
      }
   }

   private static Object deepCopy(Object value) {
      if (value instanceof Map<?, ?> map) {
         Map<String, Object> copy = new LinkedHashMap<>();
         for (Map.Entry<?, ?> entry : map.entrySet()) {
            copy.put(String.valueOf(entry.getKey()), deepCopy(entry.getValue()));
         }
         return copy;
      }
      if (value instanceof List<?> list) {
         List<Object> copy = new ArrayList<>(list.size());
         for (Object element : list) {
            copy.add(deepCopy(element));
         }
         return copy;
      }
      return value;
   }

   private static List<Map<String, Object>> confirmedItems(ClarificationReport report) {
      Object raw = report.value().get("confirmed_items");
      List<Map<String, Object>> items = new ArrayList<>();
      if (raw instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?> map) {
               items.add(map(map));
            }
         }
      }
      return items;
   }

   private static SourceManifest.Section sectionAt(SourceManifest.SourceDocument document, int line) {
      for (SourceManifest.Section section : document.sections()) {
         if (line >= section.line() && line <= section.endLine()) {
            return section;
         }
      }
      return null;
   }

   private static String criticality(Map<String, Object> item) {
      String text = (text(item.get("content"), "") + " " + text(item.get("source"), "") + " "
         + text(item.get("scope"), "") + " " + text(item.get("note"), ""))
         .toLowerCase(Locale.ROOT);
      if (text.contains("p0") || text.contains("high")) {
         return "high";
      }
      if (text.contains("p1") || text.contains("medium")) {
         return "medium";
      }
      return "high";
   }

   private static String ears(String content) {
      return EARS.matcher(content).matches() ? content : "THE SYSTEM SHALL " + content;
   }

   private static String title(String content) {
      String title = oneLine(content);
      if (title.startsWith("WHEN ") && title.contains(" THE SYSTEM SHALL ")) {
         int system = title.indexOf(" THE SYSTEM SHALL ");
         String trigger = title.substring(0, system).trim();
         if (trigger.length() > 4) {
            return trigger;
         }
      }
      return title.length() <= 80 ? title : title.substring(0, 80).trim();
   }

   private static String oneLine(String text) {
      if (text == null) {
         return "";
      }
      String line = text.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
      return BULLET.matcher(line).replaceFirst("");
   }

   /**
    * Prevents untrusted clarification text from becoming a requirement tag line. A body line that
    * begins with {@code @key=value} would otherwise be parsed as authored metadata (for example a
    * forged {@code @status=approved}); a heading marker would break the requirement hierarchy.
    */
   private static String safeBody(String content) {
      if (content.startsWith("@") || content.startsWith("#")
         || content.matches("^\\d+[.)]\\s+.*")) {
         return "Rule: " + content;
      }
      return content;
   }

   private static String text(Object value, String fallback) {
      return value instanceof String string && !string.isBlank() ? string : fallback;
   }

   private static Map<String, Object> map(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return Map.of();
      }
      @SuppressWarnings("unchecked")
      Map<String, Object> cast = (Map<String, Object>) map;
      return cast;
   }

   private byte[] json(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private ArtifactRef write(String relative, byte[] bytes) {
      return workspace.replaceAtomic(relative, bytes);
   }
}
