package io.karatelabs.ext.testflow.automation.api;

import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AuthoringContext;
import io.karatelabs.ext.testflow.automation.AuthoringResult;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.AutomationManifestValidator;
import io.karatelabs.ext.testflow.automation.ChannelCapabilities;
import io.karatelabs.ext.testflow.automation.ChannelContext;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Restricted REST authoring: exact final bytes, manifest agreement, current-T revalidation,
 * imported-evidence isolation, strong assertions and confined atomic writes.
 */
public class RestApiChannelTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Test
   public void authorSavesExactFinalBytesAndAManifestThatAgreesWithThem() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("authoring").toPath());
      RestApiChannel channel = new RestApiChannel();

      AuthoringResult result = channel.author(fixture.context());

      AutomationManifest manifest = result.manifest();
      assertEquals(ApiFixtures.CASE_ID, manifest.caseId());
      assertEquals(AutomationManifest.caseDigest(ApiFixtures.approvedCase()),
         manifest.approvedCaseDigest());
      assertEquals(AutomationManifest.IMPLEMENTED, manifest.automationStatus());
      assertEquals(AutomationManifest.NOT_VALIDATED, manifest.technicalValidation());
      assertEquals("automation/features/USR-001.feature", manifest.scriptRef());
      assertTrue(manifest.scenarioStableIds().contains("USR-001-main"));
      assertTrue(manifest.assertionIds().contains("USR-001-A1"));
      assertTrue(manifest.requirementCriteria().contains(ApiFixtures.CRITERION_1));
      assertTrue(manifest.requirementCriteria().contains(ApiFixtures.CRITERION_2));
      assertTrue("authoring never claims verified-green",
         manifest.evidenceRef().isEmpty());
      assertEquals(List.of(), manifest.authoringRunIds());
      assertTrue("manifest must validate", new AutomationManifestValidator()
         .validate(manifest).isEmpty());

      byte[] saved = ApiFixtures.read(fixture.workspace(), manifest.scriptRef());
      assertEquals("sourceDigest must be the exact final saved bytes",
         ApiFixtures.sha(saved), manifest.sourceDigest());
      assertTrue(result.artifacts().stream()
         .anyMatch(artifact -> artifact.path().equals(manifest.scriptRef())
            && artifact.sha256().equals(manifest.sourceDigest())));
      assertTrue(result.artifacts().stream()
         .anyMatch(artifact -> artifact.path().contains("technical-review")));
      assertFalse(result.usedRecording());

      Object parsed = io.karatelabs.common.Json.parseStrict(
         new String(ApiFixtures.read(fixture.workspace(),
            "automation/reviews/USR-001-technical-review.json"), StandardCharsets.UTF_8));
      Map<String, Object> review = new LinkedHashMap<>();
      ((Map<?, ?>) parsed).forEach((key, value) ->
         review.put(String.valueOf(key), value));
      assertEquals(manifest.sourceDigest(), review.get("sourceDigest"));
      assertEquals(Boolean.TRUE, review.get("passed"));
   }

   @Test
   public void authoringReReadsThePersistedApprovalAndCurrentCaseBeforeWriting() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("revalidate").toPath());
      ApiFixtures.changeCurrentExpectedResult(fixture.workspace(),
         "1. 响应状态 200\n2. 业务码 0\n3. 响应体 id 等于 CHANGED");
      RestApiChannel channel = new RestApiChannel();

      assertThrows(SecurityException.class, () -> channel.author(fixture.context()));
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void anApprovalNotPersistedInCurrentFlowStateIsNotAuthorization() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("stale-approval").toPath());
      ApprovalRecord forged = new ApprovalRecord("forged-approval", ApprovalRecord.KIND_CASES,
         "qa", "cli", "2026-11-10T00:00:00Z", "f".repeat(64), fixture.approval().snapshot());
      AuthoringContext forgedContext = new AuthoringContext(fixture.workspace(), forged,
         List.of(ApiFixtures.CASE_ID), fixture.policy(), ApiFixtures.approvedCase(),
         AutomationManifest.caseDigest(ApiFixtures.approvedCase()), ApiFixtures.channelContext());

      assertThrows(SecurityException.class,
         () -> new RestApiChannel().author(forgedContext));
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void importedPostmanCurlHarAssetsNeverWriteInventedExpectations() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("imported").toPath());
      AuthoringContext context = withFeatureAsset(fixture.context(),
         ApiFixtures.importedContractWithInvented500());

      AuthoringResult result = new RestApiChannel().author(context);

      assertEquals(AutomationManifest.NOT_IMPLEMENTED, result.manifest().automationStatus());
      assertTrue(result.manifest().scriptRef().isEmpty());
      assertTrue(result.manifest().sourceDigest().isEmpty());
      assertTrue(result.manifest().limitations().toString(),
         result.manifest().limitations().toString().contains("expectation.unapproved"));
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void weakAssertionsCannotBeSavedAsValidatedAutomation() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("weak").toPath());
      AuthoringResult result = new RestApiChannel().author(
         withFeatureAsset(fixture.context(), ApiFixtures.weakFeature().text()));

      assertEquals(AutomationManifest.NOT_IMPLEMENTED, result.manifest().automationStatus());
      String limitations = result.manifest().limitations().toString();
      assertTrue(limitations, limitations.contains("expectation.businessCode.required"));
      assertTrue(limitations, limitations.contains("expectation.body.required"));
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void authoringIsConfinedToTheApprovedTestDirectoryEvenThroughSymlinks()
      throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("symlink").toPath());
      Path outside = temp.newFolder("outside").toPath();
      Path features = fixture.workspace().root().resolve("automation/features");
      Files.deleteIfExists(features);
      Files.createSymbolicLink(features, outside);

      assertThrows(RuntimeException.class,
         () -> new RestApiChannel().author(fixture.context()));
      assertEquals(List.of(), ApiFixtures.fileNames(outside));
   }

   @Test
   public void executionPolicyMustAuthorizeTheCaseProtocol() throws Exception {
      CaseApprovalRequest.ExecutionPolicy wrongProtocol =
         new CaseApprovalRequest.ExecutionPolicy("staging", List.of("api.example.test"),
            List.of("grpc"), List.of(), List.of("qa"), List.of("secret://qa/user"),
            List.of(), List.of(), "none", 0, 2);
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("protocol").toPath(), ApiFixtures.approvedCase(), wrongProtocol);

      assertThrows(SecurityException.class,
         () -> new RestApiChannel().author(fixture.context()));
   }

   @Test
   public void barePolicySecretIdsAreTranslatedOnlyWhenAnExplicitReferenceExists()
      throws Exception {
      CaseApprovalRequest.ExecutionPolicy bare =
         new CaseApprovalRequest.ExecutionPolicy("staging", List.of("api.example.test"),
            List.of("rest"), List.of(), List.of("qa"), List.of("qa/user"),
            List.of(), List.of(), "none", 0, 2);
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("secrets").toPath(), ApiFixtures.approvedCase(), bare);
      AuthoringResult result = new RestApiChannel().author(fixture.context());

      assertEquals(AutomationManifest.IMPLEMENTED, result.manifest().automationStatus());
      byte[] saved = ApiFixtures.read(fixture.workspace(), result.manifest().scriptRef());
      String text = new String(saved, StandardCharsets.UTF_8);
      assertFalse("secret values must never be written", text.contains("qa/user"));
   }

   @Test
   public void channelSupportsOnlyExplicitApprovedRestApiCases() {
      RestApiChannel channel = new RestApiChannel();
      assertTrue(channel.supports(ApiFixtures.approvedCase()));
      assertFalse(channel.supports(io.karatelabs.ext.testflow.automation.AutomationFixtures
         .webCase()));
      assertFalse(channel.supports(io.karatelabs.ext.testflow.automation.AutomationFixtures
         .performanceCase()));
      assertFalse(channel.supports(io.karatelabs.ext.testflow.automation.AutomationFixtures
         .candidateCase()));

      ChannelCapabilities capabilities = channel.capabilities(ApiFixtures.channelContext());
      assertEquals("rest-api", capabilities.channelId());
      assertTrue(capabilities.authoring());
      assertFalse(capabilities.readyForExecution());
   }

   @Test
   public void absoluteTargetsOutsideTheExecutionPolicyAreRejected() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("target").toPath());
      String source = ApiFixtures.approvedFeature().text()
         .replace("url '/api/users/USR-001'", "url 'https://evil.test/api/users/USR-001'");

      assertThrows(SecurityException.class,
         () -> new RestApiChannel().author(withFeatureAsset(fixture.context(), source)));
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void rawSecretsInCandidateSourceAreRejectedInsteadOfSaved() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("raw-secret").toPath());
      String source = ApiFixtures.approvedFeature().text()
         .replace("request {\"name\":\"alice\"}",
            "request {\"name\":\"alice\",\"token\":\"Bearer abcdef\"}");

      assertThrows(SecurityException.class,
         () -> new RestApiChannel().author(withFeatureAsset(fixture.context(), source)));
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void stageExtensionDelegatesValidationAndSaveToTheRestrictedChannel() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("extension").toPath());
      ApiAuthoringExtension extension = new ApiAuthoringExtension(
         io.karatelabs.ext.max.jsapi.ApiTest.at(fixture.workspace().projectRoot()),
         fixture.context());
      io.karatelabs.js.SimpleObject api =
         (io.karatelabs.js.SimpleObject) extension.bindings().get("Api");

      Map<?, ?> validation = (Map<?, ?>) ((io.karatelabs.js.JavaInvokable)
         api.jsGet("validateCandidate")).invoke(ApiFixtures.approvedFeature().text());
      assertEquals(Boolean.TRUE, validation.get("passed"));

      Map<?, ?> saved = (Map<?, ?>) ((io.karatelabs.js.JavaInvokable)
         api.jsGet("saveCandidate")).invoke(ApiFixtures.approvedFeature().text());
      assertEquals("automation/features/USR-001.feature", saved.get("path"));
      assertEquals(AutomationManifest.NOT_VALIDATED, saved.get("technicalValidation"));
   }

   private AuthoringContext withFeatureAsset(AuthoringContext context, String feature) {
      Map<String, Object> assets = new LinkedHashMap<>(context.channelContext().protocolAssets());
      assets.put(ApiFixtures.FEATURE_ASSET, feature);
      ChannelContext channelContext = new ChannelContext(assets,
         context.channelContext().targetEvidence(),
         context.channelContext().availableExtensions(),
         context.channelContext().secretReferences());
      return new AuthoringContext(context.workspace(), context.approval(),
         context.selectedCaseIds(), context.executionPolicy(), context.testCase(),
         context.approvedCaseDigest(), channelContext);
   }
}
