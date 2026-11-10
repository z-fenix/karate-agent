package io.karatelabs.ext.testflow.bug;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class BugDraftServiceTest {

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final List<String> REQUIRED_SCHEMA_FIELDS = List.of(
      "schema", "bugId", "fingerprint", "status", "classification", "title", "summary",
      "requirementCriteria", "caseId", "casePriority", "scriptRef", "scenarioStableId",
      "failedStep", "assertionId", "runId", "runType", "firstSeen", "lastSeen",
      "regressionHistory", "environment", "target", "provider", "protocol", "browser",
      "mockDisclosure", "preconditions", "approvedReproductionSteps", "automationReference",
      "expected", "actual", "failureMessage", "evidence", "suppressionDisclosures",
      "severity", "priority", "owner", "externalTrackerKey", "auxiliary");

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private final BugDraftService bugs = new BugDraftService();

   @Test
   public void authoringRedAndMockOnlyFormalRedDoNotCreateBugs() {
      assertTrue(bugs.create(BugFixtures.authoringValidatedProductRed()).isEmpty());
      assertTrue(bugs.create(BugFixtures.mockOnlyFormalRed()).isEmpty());
   }

   @Test
   public void formalProductDefectCreatesRedactedLocalDraftWithFormalEvidence() {
      BugDraft bug = bugs.create(BugFixtures.completeRealProviderFormalRed()).orElseThrow();
      assertEquals("draft", bug.status());
      assertEquals("UNTRIAGED", bug.severity());
      assertEquals("UNTRIAGED", bug.priority());
      assertEquals("formal", bug.runType());
      assertTrue(bug.requiredEvidence().stream().allMatch(e -> e.origin().equals("formal_run")));
      assertFalse(bug.markdown().contains(BugFixtures.SECRET_VALUE));
   }

   @Test
   public void gateRequiresEveryMandatoryEvidenceItemFromTheExactFormalRun() {
      List<String> codes = BugEvidenceGate.codes(
         new BugEvidenceGate().validate(BugFixtures.missingRequiredFormalEvidence()));
      for (String type : List.of("approved-expectation", "real-actual", "failed-assertion",
            "terminal-run")) {
         assertTrue(codes.toString(), codes.contains("evidence.required:" + type));
      }

      List<String> mislabeled = BugEvidenceGate.codes(new BugEvidenceGate()
         .validate(BugFixtures.supplementaryEvidenceMislabeledAsRequired()));
      assertTrue(mislabeled.toString(),
         mislabeled.contains("evidence.origin:approved-expectation:user_supplied"));
   }

   @Test
   public void staleOrAuthoringDiagnosisCannotAuthorizeABug() {
      List<String> stale = BugEvidenceGate.codes(
         new BugEvidenceGate().validate(BugFixtures.wrongRunDiagnosis()));
      assertTrue(stale.toString(), stale.contains("diagnosis.run-mismatch"));

      List<String> authoring = BugEvidenceGate.codes(
         new BugEvidenceGate().validate(BugFixtures.authoringValidatedProductRed()));
      assertTrue(authoring.toString(), authoring.contains("diagnosis.not-formal"));
      assertTrue(authoring.toString(), authoring.contains("formal-run.origin"));
   }

   @Test
   public void mockModelAndOracleEvidenceCannotBecomeRealActualProof() {
      List<String> mockCodes = BugEvidenceGate.codes(
         new BugEvidenceGate().validate(BugFixtures.mockOnlyFormalRed()));
      assertTrue(mockCodes.toString(),
         mockCodes.contains("formal-run.qualified:mockOnly")
            || mockCodes.contains("target.provider-not-real"));
   }

   @Test
   public void supplementaryEvidenceKeepsItsOwnOrigin() {
      BugDraft bug = bugs.create(BugFixtures.completeRealProviderFormalRed()).orElseThrow();
      assertTrue(bug.evidence().stream().allMatch(e ->
         e.origin().equals("formal_run") || e.origin().equals("user_supplied")));
      assertTrue(bug.evidence().stream().anyMatch(e ->
         e.origin().equals("user_supplied") && e.type().equals("log")));
   }

   @Test
   public void draftPinsCaseScenarioAssertionRunAndApprovedExpectedVersusRealActual() {
      BugDraft bug = bugs.create(BugFixtures.completeRealProviderFormalRed()).orElseThrow();
      Map<String, Object> json = bug.toMap();
      assertEquals(BugFixtures.CASE_ID, json.get("caseId"));
      assertEquals(BugFixtures.SCENARIO_ID, json.get("scenarioStableId"));
      assertEquals(BugFixtures.ASSERTION_ID, json.get("assertionId"));
      assertEquals(BugFixtures.FORMAL_RUN_ID, json.get("runId"));
      assertEquals(BugFixtures.FORMAL_RUN_ID, json.get("runId"));
      assertEquals("expected-0", json.get("expected"));
      assertEquals("actual-0", json.get("actual"));
      assertEquals("product-defect-candidate", json.get("classification"));
      assertTrue(json.containsKey("fingerprint"));
      assertTrue(json.containsKey("regressionHistory"));
      assertTrue(json.containsKey("suppressionDisclosures"));
      assertNull(json.get("owner"));
      assertNull(json.get("externalTrackerKey"));
   }

   @Test
   public void auxiliaryHypothesesStayOutOfFactFieldsAndAllTenSectionsArePresent() {
      BugDraft bug = bugs.create(BugFixtures.completeRealProviderFormalRed()).orElseThrow();
      assertFalse(bug.actual().contains("possibly"));
      assertFalse(bug.expected().contains("possibly"));
      String markdown = bug.markdown();
      for (String section : List.of("输入摘要", "问题现象", "影响模块", "日志排查建议",
            "SQL 排查建议", "历史 Bug 关联", "回归范围", "风险等级", "待验证假设",
            "人工复核点")) {
         assertTrue(section, markdown.contains(section));
      }
      assertTrue(markdown.contains("possibly a server-side"));
   }

   @Test
   public void bugSchemaResourcePinsTheCompleteBugContract() {
      InputStream stream = getClass().getResourceAsStream(
         "/META-INF/karate/test-flow/bug-draft.schema.json");
      assertTrue("bug-draft.schema.json must exist", stream != null);
      JsonNode schema;
      try (InputStream input = stream) {
         schema = MAPPER.readTree(input);
      } catch (Exception e) {
         throw new IllegalStateException(e);
      }
      assertEquals("karate-test-flow-bug/v1", schema.get("properties").get("schema")
         .get("const").asText());
      JsonNode required = schema.get("required");
      for (String field : REQUIRED_SCHEMA_FIELDS) {
         assertTrue("schema must require " + field,
            required.toString().contains("\"" + field + "\""));
      }
   }

   @Test
   public void saveWritesOnlyRedactedLocalJsonAndMarkdownDrafts() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("project").toPath(), "flow-bug");
      BugDraft bug = bugs.create(BugFixtures.completeRealProviderFormalRed()).orElseThrow();
      List<ArtifactRef> written = bugs.save(workspace, bug);

      assertEquals(2, written.size());
      Path bugsJson = workspace.resolve("bugs/bugs.json");
      Path markdown = workspace.resolve("bugs/" + bug.bugId() + ".md");
      assertTrue(Files.isRegularFile(bugsJson));
      assertTrue(Files.isRegularFile(markdown));
      String json = Files.readString(bugsJson, StandardCharsets.UTF_8);
      String md = Files.readString(markdown, StandardCharsets.UTF_8);
      assertFalse(json.contains(BugFixtures.SECRET_VALUE));
      assertFalse(md.contains(BugFixtures.SECRET_VALUE));
      assertTrue(json.contains(BugFixtures.SECRET_REFERENCE));
      assertTrue(md.contains("status=draft"));
      assertTrue(md.contains("severity=UNTRIAGED"));
      assertTrue(md.contains("priority=UNTRIAGED"));
      Map<?, ?> parsed = (Map<?, ?>) Json.parseStrict(json);
      assertTrue(parsed.containsKey("bugs"));
      Map<?, ?> first = (Map<?, ?>) ((List<?>) parsed.get("bugs")).get(0);
      assertEquals("draft", first.get("status"));
      assertEquals("UNTRIAGED", first.get("severity"));
      assertEquals("UNTRIAGED", first.get("priority"));
      assertNull(first.get("owner"));
      assertNull(first.get("externalTrackerKey"));
   }

   @Test
   public void sameFingerprintKeepsFirstSeenLastSeenAndHistory() {
      BugDraft first = bugs.create(BugFixtures.completeRealProviderFormalRed()).orElseThrow();
      BugDraft second = bugs.create(BugFixtures.completeRealProviderFormalRed()).orElseThrow();
      assertEquals(first.fingerprint(), second.fingerprint());
      assertEquals(first.bugId(), second.bugId());
      assertEquals(first.firstSeen(), second.firstSeen());
      assertEquals(first.lastSeen(), second.lastSeen());
      assertEquals(List.of("formal-red-bug-0"), second.regressionHistory());
   }
}
