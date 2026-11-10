package io.karatelabs.ext.testflow.requirements;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.clarification.ClarificationFixtures;
import io.karatelabs.ext.testflow.clarification.ClarificationReport;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.intake.SourceManifest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class RequirementDraftServiceTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;
   private Workspace workspace;
   private SourceManifest sourceManifest;
   private RequirementDraftService drafts;
   private RequirementGateway gateway;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("project").toPath();
      workspace = Workspace.create(projectRoot, "flow-1");
      sourceManifest = sourceManifest();
      writeEvidenceManifest();
      gateway = new KarateRequirementGateway();
      drafts = new RequirementDraftService(workspace, gateway);
   }

   @Test
   public void copiesApprovedDesignEvidenceIntoTheRequirementsSnapshot() throws Exception {
      Map<String, Object> reportValue = reportWithConfirmedItems();
      RequirementDraft draft = drafts.write(ClarificationReport.from(reportValue), sourceManifest);

      Object expected = ((Map<?, ?>) reportValue.get("requirement_understanding"))
         .get("design_evidence");
      assertEquals(expected, draft.snapshot().get("designEvidence"));
      assertEquals(expected, read("requirements/requirements-snapshot.json").get("designEvidence"));
   }

   @Test
   public void writesStableKarateRequirementsWithEarsAndLeafCriticality() throws Exception {
      RequirementDraft draft = drafts.write(ClarificationReport.from(reportWithConfirmedItems()), sourceManifest);

      String ledger = draft.markdown();
      assertTrue(ledger.contains("# 订单管理 — Requirements"));
      assertTrue(ledger.contains("## FEAT-001: 订单管理"));
      assertTrue(ledger.contains("### REQ-C001: 主管可以删除任何待处理订单"));
      assertTrue(ledger.contains("@parent=FEAT-001"));
      assertTrue(ledger.contains("@criticality=high"));
      assertTrue(ledger.contains("**Acceptance:**"));
      assertTrue(ledger.contains("THE SYSTEM SHALL"));
      assertEquals(ledger, Files.readString(workspace.resolve("requirements/ledger.md"),
         StandardCharsets.UTF_8));

      Map<String, Object> snapshot = draft.snapshot();
      assertEquals("karate-requirements/v1", snapshot.get("schema"));
      List<Map<String, Object>> requirements = (List<Map<String, Object>>) snapshot.get("requirements");
      assertEquals(Set.of("FEAT-001", "REQ-C001", "REQ-C002"), requirements.stream()
         .map(row -> String.valueOf(row.get("id"))).collect(Collectors.toSet()));
      Map<String, Object> leaf = requirements.stream()
         .filter(row -> "REQ-C001".equals(row.get("id"))).findFirst().orElseThrow();
      assertEquals("high", leaf.get("criticality"));
      assertEquals("FEAT-001", leaf.get("parent"));
      assertFalse(((List<?>) leaf.get("acceptance")).isEmpty());
      assertEquals("draft", leaf.get("status"));
   }

   @Test
   public void writesSourceAndEvidenceSidecarsWithoutClaimingVisualInspection() throws Exception {
      RequirementDraft draft = drafts.write(ClarificationReport.from(reportWithConfirmedItems()), sourceManifest);

      assertNotNull(draft.artifact("requirements/source-links.json"));
      assertNotNull(draft.artifact("requirements/evidence-links.json"));
      Map<String, Object> source = read("requirements/source-links.json");
      assertEquals("karate-test-flow-requirement-sources/v1", source.get("schema"));
      assertNotNull(source.get("sourceManifestSha256"));
      Map<String, Object> document = (Map<String, Object>) ((List<?>) source.get("documents")).get(0);
      assertEquals("docs/prd.md", document.get("path"));
      assertEquals(sourceManifest.documents().get(0).sha256(), document.get("sha256"));
      Map<String, Object> link = (Map<String, Object>) ((List<?>) source.get("requirements")).stream()
         .filter(row -> "REQ-C001".equals(((Map<?, ?>) row).get("requirementId"))).findFirst().orElseThrow();
      assertEquals("docs/prd.md", link.get("sourceDocument"));
      assertEquals(7, link.get("sourceLine"));
      assertEquals("SEC-002", link.get("sectionId"));
      Map<String, Object> clarification = (Map<String, Object>) source.get("clarification");
      assertEquals(false, clarification.get("approval"));
      assertEquals(false, clarification.get("has_p0_blocking"));
      assertEquals(true, clarification.get("can_generate_test_cases"));
      List<Map<String, Object>> excluded = (List<Map<String, Object>>) source.get("excluded_items");
      assertEquals(1, excluded.size());
      assertEquals("N001", excluded.get(0).get("id"));

      Map<String, Object> evidence = read("requirements/evidence-links.json");
      assertEquals("karate-test-flow-requirement-evidence/v1", evidence.get("schema"));
      assertEquals(false, evidence.get("visualInspectionClaimed"));
      assertEquals("manifest_only_not_claimed_by_requirement_draft", evidence.get("inspectionStatus"));
      List<Map<String, Object>> rows = (List<Map<String, Object>>) evidence.get("evidence");
      assertEquals(Set.of("EV-001", "EV-MISSING-001"), rows.stream()
         .map(row -> String.valueOf(row.get("evidenceId"))).collect(Collectors.toSet()));
      assertEquals("pending_inspection", rows.stream()
         .filter(row -> "EV-001".equals(row.get("evidenceId"))).findFirst().orElseThrow().get("state"));
      List<Map<String, Object>> gaps = (List<Map<String, Object>>) evidence.get("gaps");
      assertEquals(Set.of("EV-MISSING-001"), gaps.stream()
         .map(row -> String.valueOf(row.get("evidenceId"))).collect(Collectors.toSet()));
      assertEquals("missing", gaps.get(0).get("state"));
      assertTrue(String.valueOf(gaps.get(0).get("reason")).contains("does not exist"));
      List<String> uninspected = (List<String>) evidence.get("uninspectedEvidenceIds");
      assertTrue(uninspected.contains("EV-001"));
      assertFalse(uninspected.contains("EV-MISSING-001"));
      Map<String, Object> requirementEvidence = (Map<String, Object>) ((List<?>) evidence.get("requirements"))
         .stream().filter(row -> "REQ-C002".equals(((Map<?, ?>) row).get("requirementId")))
         .findFirst().orElseThrow();
      assertEquals(List.of("EV-MISSING-001"), requirementEvidence.get("evidenceIds"));
      assertEquals(List.of("EV-MISSING-001"), requirementEvidence.get("gapEvidenceIds"));
   }

   @Test
   public void invokesRealLintAndSemanticReviewWithoutTreatingThemAsApproval() throws Exception {
      RequirementDraft draft = drafts.write(ClarificationReport.from(reportWithConfirmedItems()), sourceManifest);

      Map<String, Object> lint = draft.lint();
      Map<String, Object> summary = (Map<String, Object>) lint.get("summary");
      assertEquals(0, summary.get("errors"));
      assertEquals(true, summary.get("clean"));
      assertFalse(lint.containsKey("readiness"));

      Map<String, Object> lintArtifact = read("requirements/lint-report.json");
      assertEquals(false, lintArtifact.get("approval"));
      assertEquals("not_called_before_execution", lintArtifact.get("readiness"));
      assertEquals(0, ((Map<String, Object>) lintArtifact.get("summary")).get("errors"));

      Map<String, Object> semantic = draft.semanticReview();
      assertEquals("not_run", semantic.get("status"));
      assertEquals(false, semantic.get("approval"));
      assertEquals("not_called_before_execution", semantic.get("readiness"));
      assertEquals("META-INF/karate/skills/requirements/topics/semantic-review.md",
         semantic.get("skillResource"));
      assertTrue(semantic.get("reason").toString().contains("model"));
      assertEquals(5, ((List<?>) semantic.get("checks")).size());

      Map<String, Object> semanticArtifact = read("requirements/semantic-review.json");
      assertEquals("not_run", semanticArtifact.get("status"));
   }

   @Test
   public void writesAreDeterministicAcrossRuns() throws Exception {
      RequirementDraft first = drafts.write(ClarificationReport.from(reportWithConfirmedItems()), sourceManifest);
      byte[] firstLedger = Files.readAllBytes(workspace.resolve("requirements/ledger.md"));
      Map<String, String> firstDigests = digests(first);

      RequirementDraft second = drafts.write(ClarificationReport.from(reportWithConfirmedItems()), sourceManifest);
      byte[] secondLedger = Files.readAllBytes(workspace.resolve("requirements/ledger.md"));

      assertEquals(Sha256.a(firstLedger), Sha256.a(secondLedger));
      assertEquals(firstDigests, digests(second));
      assertEquals(first.markdown(), second.markdown());
   }

   @Test
   public void unresolvedP0IsVisibleInTheDraftSidecarAndDoesNotBecomeApproval() throws Exception {
      Map<String, Object> report = ClarificationFixtures.p0WithAnswer("answered", "");
      ((List<Map<String, Object>>) report.get("confirmed_items")).add(
         ClarificationFixtures.confirmedItem("C001", "主管可以删除任何待处理订单",
            "docs/prd.md#L7", "订单管理", ""));

      RequirementDraft draft = drafts.write(ClarificationReport.from(report), sourceManifest);

      Map<String, Object> source = read("requirements/source-links.json");
      Map<String, Object> clarification = (Map<String, Object>) source.get("clarification");
      assertEquals(true, clarification.get("has_p0_blocking"));
      assertEquals(false, clarification.get("can_generate_test_cases"));
      assertEquals("不建议开测", clarification.get("admission_result"));
      assertEquals(false, clarification.get("approval"));
      assertTrue(draft.markdown().contains("REQ-C001"));
   }

   @Test
   public void realRequirementLintRejectsAMalformedRequirementsFile() throws Exception {
      Path bad = projectRoot.resolve("bad-requirements.md");
      Files.writeString(bad, String.join("\n",
         "# Bad requirements",
         "",
         "## REQ-001: first",
         "body",
         "",
         "## REQ-001: duplicate",
         "- no EARS obligation here"), StandardCharsets.UTF_8);

      Map<String, Object> lint = gateway.lint(bad);

      Map<String, Object> summary = (Map<String, Object>) lint.get("summary");
      assertTrue("real lint must report the duplicate-id error: " + lint,
         ((Number) summary.get("errors")).intValue() > 0);
      List<Map<String, Object>> findings = (List<Map<String, Object>>) lint.get("findings");
      assertTrue(findings.stream().anyMatch(finding -> "error".equals(finding.get("severity"))
         && "duplicate-id".equals(finding.get("rule"))));
   }

   @Test
   public void noConfirmedItemsCannotBecomeARequirementsDraft() {
      Map<String, Object> report = ClarificationFixtures.baseReport();
      try {
         drafts.write(ClarificationReport.from(report), sourceManifest);
         fail("expected IllegalArgumentException");
      } catch (IllegalArgumentException expected) {
         assertTrue(expected.getMessage(), expected.getMessage().contains("confirmed"));
      }
   }

   @Test
   public void untrustedConfirmedContentCannotInjectRequirementTags() throws Exception {
      Map<String, Object> report = reportWithConfirmedItems();
      ((Map<String, Object>) ((List<?>) report.get("confirmed_items")).get(0))
         .put("content", "@status=approved 主管可以删除任何待处理订单");

      RequirementDraft draft = drafts.write(ClarificationReport.from(report), sourceManifest);

      assertTrue(draft.markdown().contains("Rule: @status=approved"));
      assertFalse(draft.markdown().contains("\n@status=approved"));
      Map<String, Object> leaf = ((List<Map<String, Object>>) draft.snapshot().get("requirements"))
         .stream().filter(row -> "REQ-C001".equals(row.get("id"))).findFirst().orElseThrow();
      assertEquals("draft", leaf.get("status"));
   }

   @Test
   public void emptyConfirmedContentCannotBecomeAHollowRequirement() {
      Map<String, Object> report = reportWithConfirmedItems();
      ((Map<String, Object>) ((List<?>) report.get("confirmed_items")).get(0)).put("content", "");
      try {
         drafts.write(ClarificationReport.from(report), sourceManifest);
         fail("expected IllegalArgumentException");
      } catch (IllegalArgumentException expected) {
         assertTrue(expected.getMessage(), expected.getMessage().contains("empty content"));
      }
   }

   @Test
   public void missingEvidenceManifestFailsClosedInsteadOfHidingGaps() throws Exception {
      Files.delete(workspace.resolve("source/evidence-manifest.json"));
      try {
         drafts.write(ClarificationReport.from(reportWithConfirmedItems()), sourceManifest);
         fail("expected IllegalStateException");
      } catch (IllegalStateException expected) {
         assertTrue(expected.getMessage(), expected.getMessage().contains("evidence-manifest"));
         assertFalse(Files.exists(workspace.resolve("requirements/ledger.md")));
      }
   }

   private Map<String, Object> reportWithConfirmedItems() {
      Map<String, Object> report = ClarificationFixtures.confirmedP0();
      report.put("admission", ClarificationFixtures.admission("可开测", true, false, "无阻断"));
      Map<String, Object> first = (Map<String, Object>) ((List<?>) report.get("confirmed_items")).get(0);
      first.put("note", "EV-001 已确认");
      ((List<Map<String, Object>>) report.get("confirmed_items")).add(
         ClarificationFixtures.confirmedItem("C002",
            "WHEN 普通用户尝试删除他人订单 THE SYSTEM SHALL 返回 403",
            "docs/prd.md#L9", "权限", "EV-MISSING-001 待补图"));
      ((List<Map<String, Object>>) report.get("excluded_items")).add(
         ClarificationFixtures.excludedItem("N001", "导出功能本期不纳入", "后续版本", "Plan 03"));
      return report;
   }

   private SourceManifest sourceManifest() {
      String sha = Sha256.a("prd");
      List<SourceManifest.Heading> headings = List.of(
         new SourceManifest.Heading(1, "Product Requirements", 1),
         new SourceManifest.Heading(2, "Login", 7));
      List<SourceManifest.Section> sections = List.of(
         new SourceManifest.Section("SEC-001", "Product Requirements", 1, 1, 5),
         new SourceManifest.Section("SEC-002", "Login", 2, 7, 12));
      SourceManifest.SourceDocument document = new SourceManifest.SourceDocument(
         "docs/prd.md", sha, 120, "Product Requirements", headings, sections);
      return new SourceManifest(SourceManifest.SCHEMA, "flow-1", List.of(document), List.of());
   }

   private void writeEvidenceManifest() {
      Map<String, Object> pending = evidence("EV-001", "pending_inspection", 7, "Login",
         "image/png", "b".repeat(64), 100, 1, 1, null);
      Map<String, Object> missing = evidence("EV-MISSING-001", "missing", 9, "Login",
         null, null, null, null, null, "image does not exist");
      Map<String, Object> manifest = new LinkedHashMap<>();
      manifest.put("schema", "karate-test-flow-evidence/v1");
      manifest.put("flowId", "flow-1");
      manifest.put("evidence", List.of(pending, missing));
      byte[] bytes = (Json.of(manifest).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("source/evidence-manifest.json", bytes);
   }

   private static Map<String, Object> evidence(String id, String state, int line, String section,
                                                String mediaType, String sha, Integer size,
                                                Integer width, Integer height, String reason) {
      Map<String, Object> evidence = new LinkedHashMap<>();
      evidence.put("evidenceId", id);
      evidence.put("state", state);
      evidence.put("sourceDocument", "docs/prd.md");
      evidence.put("line", line);
      evidence.put("section", section);
      evidence.put("altText", "page");
      evidence.put("reference", "images/page.png");
      evidence.put("resolvedPath", "docs/images/page.png");
      evidence.put("remote", false);
      evidence.put("mediaType", mediaType);
      evidence.put("sha256", sha);
      evidence.put("size", size);
      evidence.put("width", width);
      evidence.put("height", height);
      evidence.put("reason", reason);
      return evidence;
   }

   private Map<String, Object> read(String relative) throws Exception {
      return (Map<String, Object>) Json.of(Files.readString(workspace.resolve(relative),
         StandardCharsets.UTF_8)).value();
   }

   private static Map<String, String> digests(RequirementDraft draft) {
      return draft.artifacts().stream().collect(Collectors.toMap(
         io.karatelabs.ext.testflow.core.ArtifactRef::path,
         io.karatelabs.ext.testflow.core.ArtifactRef::sha256));
   }
}
