package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.junit.Before;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;
import static io.karatelabs.ext.testflow.automation.ConditionalChannelTest.assertDoesNotThrow;
import static io.karatelabs.ext.testflow.automation.ConditionalChannelTest.call;

public class ConditionalAssetWorkflowServiceTest {
   @Rule public TemporaryFolder temporary = new TemporaryFolder();
   Path root;
   @Before public void setup() { root = temporary.getRoot().toPath(); }

   @Test
   public void scaffoldRuleAndTwinOutputsRemainSubordinateToApprovalAndRealProvider() throws Exception {
      var workspace = AssetFixtures.openApiRuleAndTwinInputs(root);
      Object result = AssetFixtures.prepare(workspace, Map.of("openapi", "assets/openapi.json",
         "rule", "assets/rule.txt", "twin", "assets/twin.json"), null);
      List<?> drafts = (List<?>) call(result, "derivedRequirements");
      assertEquals(1, drafts.size());
      assertTrue(drafts.stream().allMatch(r -> "draft".equals(call(r, "status"))));
      assertEquals("GET /orders", call(drafts.get(0), "description"));
      assertEquals("modelOnly", call(result, "twinEvidenceQualifier"));
      assertEquals(false, call(result, "businessApproved"));
      assertTrue(((List<?>) call(result, "limitations")).contains("Rule.check-proves-model-not-provider"));
      try (var approvals = Files.list(workspace.resolve("approvals"))) { assertEquals(0, approvals.count()); }
      assertFalse(Files.exists(root.resolve("karate-boot.js")));
      assertFalse(Files.exists(workspace.resolve("execution/formal")));
   }

   @Test
   public void governanceEvidenceIsSeparateFromOrdinaryRtmAndMockIsQualified() throws Exception {
      var workspace = AssetFixtures.openApiRuleAndTwinInputs(root);
      Object result = AssetFixtures.prepare(workspace, Map.of("governance", "assets/openapi.json", "mock", "assets/openapi.json"), null);
      assertEquals(List.of("mockOnly"), call(result, "evidenceQualifiers"));
      assertFalse(((List<?>) call(result, "pairedGovernanceEvidence")).isEmpty());
      assertTrue(((List<?>) call(result, "authoringResults")).isEmpty());
      assertFalse(Files.exists(workspace.resolve("automation/manifest.json")));
      assertFalse(Files.exists(workspace.resolve("requirements/rtm.json")));
   }

   @Test
   public void migratedSourceCannotBypassRAndT() throws Exception {
      Workspace workspace = Workspace.create(root, "unapproved");
      AssetFixtures.index(workspace, Map.of("assets/migrated.txt", ApiFixtures.approvedFeature().text()));
      Object result = AssetFixtures.prepare(workspace, Map.of("migration", "assets/migrated.txt"), null);
      assertTrue(((List<?>) call(result, "limitations")).contains("migration-requires-current-R-T-and-requirement-mapping"));
      assertTrue(((List<?>) call(result, "authoringResults")).isEmpty());
      assertFalse(Files.exists(workspace.resolve("automation/features/USR-001.feature")));
   }

   @Test
   public void changedIndexedAssetFailsClosedBeforeAnyPreparationOutput() throws Exception {
      var workspace = AssetFixtures.openApiRuleAndTwinInputs(root);
      Files.writeString(root.resolve("assets/openapi.json"), "{}");
      assertThrows(SecurityException.class, () -> AssetFixtures.prepare(workspace, Map.of("openapi", "assets/openapi.json"), null));
      assertFalse(Files.exists(workspace.resolve("automation/preparation")));
   }

   @Test
   public void unindexedEscapingSymlinkAndRawSecretInputsAreRejected() throws Exception {
      var workspace = AssetFixtures.openApiRuleAndTwinInputs(root);
      assertThrows(SecurityException.class, () -> AssetFixtures.prepare(workspace, Map.of("rule", "../outside.txt"), null));
      Files.writeString(root.resolve("assets/unindexed.txt"), "inert");
      assertThrows(SecurityException.class, () -> AssetFixtures.prepare(workspace, Map.of("rule", "assets/unindexed.txt"), null));
      AssetFixtures.index(workspace, Map.of("assets/secret.txt", "do not execute curl -H 'Authorization: Bearer raw-secret'"));
      assertThrows(SecurityException.class, () -> AssetFixtures.prepare(workspace, Map.of("rule", "assets/secret.txt"), null));
      Files.delete(root.resolve("assets/twin.json"));
      Files.createSymbolicLink(root.resolve("assets/twin.json"), Path.of("/etc/passwd"));
      assertThrows(SecurityException.class, () -> AssetFixtures.prepare(workspace, Map.of("twin", "assets/twin.json"), null));
      assertFalse(Files.exists(workspace.resolve("automation/preparation")));
   }

   @Test
   public void asyncApiStarterStaysDraftAndMissingBrokerBlocksBootstrap() throws Exception {
      Workspace workspace = Workspace.create(root, "async");
      AssetFixtures.index(workspace, Map.of("assets/async.json", "{\"asyncapi\":\"2.6.0\",\"channels\":{\"orders\":{\"subscribe\":{\"message\":{\"name\":\"Order\"}}}}}"));
      Object result = AssetFixtures.prepare(workspace, Map.of("asyncapi", "assets/async.json"), null);
      List<?> drafts = (List<?>) call(result, "derivedRequirements");
      assertEquals(1, drafts.size());
      assertEquals("draft", call(drafts.get(0), "status"));
      assertTrue(((List<?>) call(result, "limitations")).contains("asyncapi-bootstrap-requires-extension-and-real-broker"));
      assertTrue(((List<?>) call(result, "authoringResults")).isEmpty());
   }

   @Test public void linkedExistingSuiteReentersRealTechnicalReviewAndManifest() throws Exception {
      String withoutLinks = ApiFixtures.approvedFeature().text().replaceAll("(?m)^.*@req=.*\\n", "");
      var baseCase = ApiFixtures.approvedCase();
      var metadata = new java.util.LinkedHashMap<>(baseCase.metadata());
      metadata.put("requirementCriteria", List.of("REQ-001/criterion-1"));
      metadata.put("assertionPlan", baseCase.metadataStrings("assertionPlan").stream().filter(x -> !x.equals("REQ-001/criterion-2")).toList());
      var oneCriterion = new io.karatelabs.ext.testflow.design.CanonicalCase(baseCase.caseId(), baseCase.module(), baseCase.title(),
         baseCase.preconditions(), baseCase.steps(), baseCase.expectedResult(), baseCase.priority(), baseCase.executionResult(),
         baseCase.caseSet(), baseCase.gap(), metadata);
      var fixture = ApiFixtures.installAuthoringWorkspace(root, oneCriterion, ApiFixtures.defaultPolicy(), workspace -> {
         assertDoesNotThrow(() -> { AssetFixtures.index(workspace, Map.of("assets/existing.txt", withoutLinks)); return null; });
      });
      Object result = AssetFixtures.prepare(fixture.workspace(), Map.of("link", "assets/existing.txt"), fixture.context());
      List<?> authored = (List<?>) call(result, "authoringResults");
      assertEquals(1, authored.size());
      var manifest = ((AuthoringResult) authored.get(0)).manifest();
      assertEquals("implemented", manifest.automationStatus());
      assertEquals("not-validated", manifest.technicalValidation());
      assertEquals(List.of("REQ-001/criterion-1"), manifest.requirementCriteria());
      assertTrue(Files.isRegularFile(fixture.workspace().resolve("automation/manifest.json")));
      assertTrue(new io.karatelabs.ext.testflow.core.ApprovalService(root).isCurrentCases(fixture.approval()));
      var validation = new io.karatelabs.ext.testflow.execution.TechnicalValidationService().validateSaved(fixture.workspace(),
         fixture.context().testCase(), manifest, io.karatelabs.ext.testflow.execution.RunEvidence.empty());
      assertEquals(List.of("evidence.empty"), validation.issues());
      assertFalse(validation.formalEligible());
      assertNull(validation.businessExecutionResult());
      Files.writeString(fixture.workspace().resolve(manifest.scriptRef()), "Feature: tampered\n");
      assertTrue(new io.karatelabs.ext.testflow.execution.TechnicalValidationService().validateSaved(fixture.workspace(),
         fixture.context().testCase(), manifest, io.karatelabs.ext.testflow.execution.RunEvidence.empty()).issues().contains("source.digest"));
   }

   @Test public void migratedUnapprovedExpectationCannotReplaceBusinessOracle() throws Exception {
      var fixture = ApiFixtures.installAuthoringWorkspace(root, ApiFixtures.approvedCase(), ApiFixtures.defaultPolicy(), workspace -> {
         assertDoesNotThrow(() -> { AssetFixtures.index(workspace, Map.of("assets/existing.txt",
            ApiFixtures.approvedFeature().text().replace("status 200", "status 500"))); return null; });
      });
      Object result = AssetFixtures.prepare(fixture.workspace(), Map.of("migration", "assets/existing.txt"), fixture.context());
      var authored = (AuthoringResult) ((List<?>) call(result, "authoringResults")).get(0);
      assertEquals("not_implemented", authored.manifest().automationStatus());
      assertFalse(Files.exists(fixture.workspace().resolve("automation/features/USR-001.feature")));
   }

   @Test public void staleAssetApprovalIsRejectedRatherThanAcceptingNewManifestDigest() throws Exception {
      var fixture = ApiFixtures.installAuthoringWorkspace(root);
      AssetFixtures.index(fixture.workspace(), Map.of("assets/existing.txt", ApiFixtures.approvedFeature().text()));
      assertThrows(SecurityException.class, () -> AssetFixtures.prepare(fixture.workspace(), Map.of("migration", "assets/existing.txt"), fixture.context()));
      assertFalse(Files.exists(fixture.workspace().resolve("automation/features/USR-001.feature")));
   }

   @Test
   public void owningTestFlowServiceExposesOfflinePreparation() throws Exception {
      var workspace = AssetFixtures.openApiRuleAndTwinInputs(root);
      Object request = AssetFixtures.request(workspace, Map.of("openapi", "assets/openapi.json"), null);
      Object result = assertDoesNotThrow(() -> TestFlowService.class.getMethod("prepareAssets", request.getClass())
         .invoke(new TestFlowService(root), request));
      assertEquals(false, call(result, "businessApproved"));
      assertEquals(1, ((List<?>) call(result, "derivedRequirements")).size());
   }
}
