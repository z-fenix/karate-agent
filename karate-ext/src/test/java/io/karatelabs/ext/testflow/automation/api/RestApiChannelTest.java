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

      String secretSource = ApiFixtures.approvedFeature().text()
         .replace("request {\"name\":\"alice\"}",
            "request {\"name\":\"alice\",\"token\":\"AIzaSyD-1234567890\"}");
      Map<?, ?> secretValidation = (Map<?, ?>) ((io.karatelabs.js.JavaInvokable)
         api.jsGet("validateCandidate")).invoke(secretSource);
      assertEquals(Boolean.FALSE, secretValidation.get("passed"));
      assertTrue(secretValidation.get("issues").toString().contains("source.rawSecret"));

      String variableTarget = ApiFixtures.approvedFeature().text()
         .replace("url '/api/users/USR-001'", "url '${baseUrl}/api/users/USR-001'");
      Map<?, ?> targetValidation = (Map<?, ?>) ((io.karatelabs.js.JavaInvokable)
         api.jsGet("validateCandidate")).invoke(variableTarget);
      assertEquals(Boolean.FALSE, targetValidation.get("passed"));
      assertTrue(targetValidation.get("issues").toString()
         .contains("request.path.unresolved"));
   }

   @Test
   public void commentOnlyNoOpSourceIsNeverSavedAsImplemented() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("comment-only").toPath());
      AuthoringResult result = new RestApiChannel().author(withFeatureAsset(
         fixture.context(), ApiFixtures.commentsOnlyNoOpFeature().text()));

      assertEquals(AutomationManifest.NOT_IMPLEMENTED, result.manifest().automationStatus());
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void sourceWithoutRealStableIdsIsNotSavedOrSynthesized() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("no-stable-ids").toPath());
      AuthoringResult result = new RestApiChannel().author(withFeatureAsset(
         fixture.context(), ApiFixtures.featureWithoutStableIds().text()));

      assertEquals(AutomationManifest.NOT_IMPLEMENTED, result.manifest().automationStatus());
      assertTrue(result.manifest().scenarioStableIds().isEmpty());
      assertTrue(result.manifest().assertionIds().isEmpty());
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void wrongApprovedBodyLiteralIsNeverSaved() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("wrong-literal").toPath());
      AuthoringResult result = new RestApiChannel().author(withFeatureAsset(
         fixture.context(), ApiFixtures.wrongBodyLiteralFeature().text()));

      assertEquals(AutomationManifest.NOT_IMPLEMENTED, result.manifest().automationStatus());
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void taskOneRecognizedRawSecretShapesAreRejectedInCandidateSource() throws Exception {
      for (String secret : List.of("AIzaSyD-1234567890abcdef",
         "pk_live_1234567890abcdef", "github_pat_1234567890")) {
         ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
            temp.newFolder("secret-" + Math.abs(secret.hashCode())).toPath());
         String source = ApiFixtures.approvedFeature().text()
            .replace("request {\"name\":\"alice\"}",
               "request {\"name\":\"alice\",\"token\":\"" + secret + "\"}");

         assertThrows(SecurityException.class,
            () -> new RestApiChannel().author(withFeatureAsset(fixture.context(), source)));
      }
   }

   @Test
   public void unresolvedVariableBuiltTargetsFailClosed() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("variable-target").toPath());
      String source = ApiFixtures.approvedFeature().text()
         .replace("url '/api/users/USR-001'", "url '${baseUrl}/api/users/USR-001'");

      assertThrows(SecurityException.class,
         () -> new RestApiChannel().author(withFeatureAsset(fixture.context(), source)));
   }

   @Test
   public void authoringPreservesApprovedExecutionResultAndPinsActualSourceIds()
      throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("execution-result").toPath());
      AuthoringResult result = new RestApiChannel().author(fixture.context());

      assertEquals("未执行", ApiFixtures.approvedCase().executionResult());
      assertEquals("未执行", ApiFixtures.currentCase(fixture.workspace()).executionResult());
      assertEquals(List.of("USR-001-main"), result.manifest().scenarioStableIds());
      assertEquals(result.manifest().assertionIds(),
         List.of("USR-001-A1", "USR-001-A2", "USR-001-A3", "USR-001-A4"));
   }

   @Test
   public void selfConsistentButDoctoredApprovalPolicyFailsTRecomputation() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("doctored-policy").toPath());
      CaseApprovalRequest.ExecutionPolicy doctored =
         new CaseApprovalRequest.ExecutionPolicy("staging", List.of("api.example.test"),
            List.of("rest"), List.of(), List.of("qa"), List.of("secret://qa/user"),
            List.of(), List.of(), "none", 99, 2);
      ApiFixtures.doctorPersistedPolicy(fixture.workspace(), fixture.approval(), doctored);
      List<String> selected = ApiFixtures.currentSelectedCaseIds(fixture.workspace());
      AuthoringContext context = new AuthoringContext(fixture.workspace(), fixture.approval(),
         selected, doctored, ApiFixtures.approvedCase(),
         AutomationManifest.caseDigest(ApiFixtures.approvedCase()), ApiFixtures.channelContext());

      assertThrows(SecurityException.class,
         () -> new RestApiChannel().author(context));
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void responseLiteralUrlsTemplatesAndSecretShapesAreNotRequestPolicyViolations()
      throws Exception {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase =
         ApiFixtures.caseWithResponseUrlAndSecretLikeLiterals();
      String source = new ApiAssertionMapper().renderFeature(testCase);

      List<io.karatelabs.ext.testflow.core.ValidationIssue> issues =
         RestApiChannel.candidatePolicyIssues(testCase, ApiFixtures.channelContext(),
            ApiFixtures.installAuthoringWorkspace(temp.newFolder("response-literals").toPath())
               .policy(), source);
      assertTrue(issues.toString(), issues.isEmpty());
      assertTrue(new ApiTechnicalReviewGate().review(testCase, FeatureSource.of(source)).passed());
   }

   @Test
   public void recordAndSnapshotSelfConsistentStaleTIsRejectedByRecomputation() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("self-consistent-stale").toPath());
      CaseApprovalRequest.ExecutionPolicy doctored =
         new CaseApprovalRequest.ExecutionPolicy("staging", List.of("api.example.test"),
            List.of("rest"), List.of(), List.of("qa"), List.of("secret://qa/user"),
            List.of(), List.of(), "none", 99, 2);
      ApprovalRecord doctoredApproval = ApiFixtures.doctorPersistedPolicySelfConsistent(
         fixture.workspace(), fixture.approval(), doctored);
      List<String> selected = ApiFixtures.currentSelectedCaseIds(fixture.workspace());
      AuthoringContext context = new AuthoringContext(fixture.workspace(), doctoredApproval,
         selected, doctored, ApiFixtures.approvedCase(),
         AutomationManifest.caseDigest(ApiFixtures.approvedCase()), ApiFixtures.channelContext());

      assertThrows(SecurityException.class,
         () -> new RestApiChannel().author(context));
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void rawSecretsOutsideResponseLiteralsAreRejectedAndNeverPersisted() throws Exception {
      List<FeatureSource> sources = List.of(
         ApiFixtures.featureWithPrintSecret(),
         ApiFixtures.featureWithCommentSecret(),
         ApiFixtures.featureWithFeatureTitleSecret(),
         ApiFixtures.featureWithScenarioNameSecret(),
         ApiFixtures.featureWithScenarioTagSecret());
      for (FeatureSource source : sources) {
         List<io.karatelabs.ext.testflow.core.ValidationIssue> issues =
            RestApiChannel.candidatePolicyIssues(ApiFixtures.approvedCase(),
               ApiFixtures.channelContext(), ApiFixtures.defaultPolicy(), source.text());
         assertTrue(source.text(), issues.toString().contains("source.rawSecret"));
      }

      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("comment-secret").toPath());
      assertThrows(SecurityException.class, () -> new RestApiChannel().author(
         withFeatureAsset(fixture.context(), ApiFixtures.featureWithCommentSecret().text())));
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void printSecretSourceIsNeverSaved() throws Exception {
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("print-secret").toPath());
      assertThrows(SecurityException.class, () -> new RestApiChannel().author(
         withFeatureAsset(fixture.context(), ApiFixtures.featureWithPrintSecret().text())));
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void trailingCommentSecretsAfterResponseAssertionsAreRejected() throws Exception {
      String source = ApiFixtures.approvedFeature().text().replace(
         "match response.id == 'USR-001'",
         "match response.id == 'USR-001' # " + ApiFixtures.RAW_SECRET);
      List<io.karatelabs.ext.testflow.core.ValidationIssue> issues =
         RestApiChannel.candidatePolicyIssues(ApiFixtures.approvedCase(),
            ApiFixtures.channelContext(), ApiFixtures.defaultPolicy(), source);
      assertTrue(issues.toString(), issues.toString().contains("source.rawSecret"));

      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("trailing-comment-secret").toPath());
      assertThrows(SecurityException.class, () -> new RestApiChannel().author(
         withFeatureAsset(fixture.context(), source)));
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void hashInsideQuotedResponseLiteralIsNotTreatedAsAComment() throws Exception {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase = ApiFixtures.withTexts(
         ApiFixtures.approvedCase(), ApiFixtures.approvedCase().expectedResult(),
         ApiFixtures.approvedCase().steps(),
         List.of("GET /api/users/USR-001", "request body {\"name\":\"alice\"}",
            "status 200", "business.code 0", "body.id USR-001", "body.name alice",
            "body.message \"not found # ok\"", ApiFixtures.CRITERION_1,
            ApiFixtures.CRITERION_2));
      String source = new ApiAssertionMapper().renderFeature(testCase);
      assertTrue(source, source.contains("match response.message == \"not found # ok\""));

      List<io.karatelabs.ext.testflow.core.ValidationIssue> issues =
         RestApiChannel.candidatePolicyIssues(testCase, ApiFixtures.channelContext(),
            ApiFixtures.defaultPolicy(), source);
      assertTrue(issues.toString(), issues.isEmpty());
      assertTrue(source, new ApiTechnicalReviewGate().review(testCase, FeatureSource.of(source))
         .passed());
   }

   @Test
   public void methodUrlStatusAndBusinessTrailingCommentsAreStrippedOutsideQuotes()
      throws Exception {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase = ApiFixtures.withTexts(
         ApiFixtures.approvedCase(),
         "1. 响应状态 200\n2. 业务码 0\n3. 响应体 id 等于 USR-001\n4. 响应体 name 等于 alice",
         "GET /api/users/USR-001#frag\nrequest body {\"name\":\"alice\"}",
         List.of("GET /api/users/USR-001#frag", "request body {\"name\":\"alice\"}",
            "status 200", "business.code 0", "body.id USR-001", "body.name alice",
            ApiFixtures.CRITERION_1, ApiFixtures.CRITERION_2));
      String source = ApiFixtures.approvedFeature().text()
         .replace("* method get", "* method get # approved method")
         .replace("* url '/api/users/USR-001'",
            "* url '/api/users/USR-001#frag' # approved url")
         .replace("* status 200", "* status 200 # approved status")
         .replace("* match response.code == 0",
            "* match response.code == 0 # approved business code");
      List<io.karatelabs.ext.testflow.core.ValidationIssue> issues =
         RestApiChannel.candidatePolicyIssues(testCase, ApiFixtures.channelContext(),
            ApiFixtures.defaultPolicy(), source);
      assertTrue(issues.toString(), issues.isEmpty());
      assertTrue(source, new ApiTechnicalReviewGate().review(testCase, FeatureSource.of(source))
         .passed());
   }

   @Test
   public void responseLookingLineInsideADocstringIsFullyScannedAndRejected() throws Exception {
      String source = ApiFixtures.approvedFeature().text().replace(
         "    * method get\n",
         "    * method get\n"
            + "      \"\"\"\n"
            + "      * match response.id == '" + ApiFixtures.RAW_SECRET + "'\n"
            + "      \"\"\"\n");
      List<io.karatelabs.ext.testflow.core.ValidationIssue> issues =
         RestApiChannel.candidatePolicyIssues(ApiFixtures.approvedCase(),
            ApiFixtures.channelContext(), ApiFixtures.defaultPolicy(), source);
      assertTrue(source, issues.toString().contains("source.rawSecret"));
      FeatureSource parsed = FeatureSource.of(source);
      assertTrue("the docstring source must parse as a feature", parsed.feature() != null);
      assertTrue("the response-looking line must be docstring content, not a step",
         parsed.feature().getSections().get(0).getScenario().getSteps().get(0)
            .getDocString().contains(ApiFixtures.RAW_SECRET));

      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("docstring-secret").toPath());
      assertThrows(SecurityException.class, () -> new RestApiChannel().author(
         withFeatureAsset(fixture.context(), source)));
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void responseLookingLineInsideAFeatureDescriptionIsFullyScannedAndRejected()
      throws Exception {
      String source = ApiFixtures.approvedFeature().text().replace(
         "Feature: USR-001 approved REST scenario\n",
         "Feature: USR-001 approved REST scenario\n"
            + "  * match response.id == '" + ApiFixtures.RAW_SECRET + "'\n");
      List<io.karatelabs.ext.testflow.core.ValidationIssue> issues =
         RestApiChannel.candidatePolicyIssues(ApiFixtures.approvedCase(),
            ApiFixtures.channelContext(), ApiFixtures.defaultPolicy(), source);
      assertTrue(source, issues.toString().contains("source.rawSecret"));
      FeatureSource parsed = FeatureSource.of(source);
      assertTrue("the description source must parse as a feature", parsed.feature() != null);
      assertTrue("the response-looking line must be feature description text, not a step",
         parsed.feature().getDescription() != null
            && parsed.feature().getDescription().contains(ApiFixtures.RAW_SECRET));

      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(
         temp.newFolder("description-secret").toPath());
      assertThrows(SecurityException.class, () -> new RestApiChannel().author(
         withFeatureAsset(fixture.context(), source)));
      assertEquals(List.of(), ApiFixtures.fileNames(
         fixture.workspace().root().resolve("automation/features")));
   }

   @Test
   public void benignTrailingCommentAfterAResponseAssertionIsAccepted() {
      String source = ApiFixtures.approvedFeature().text().replace(
         "match response.id == 'USR-001'",
         "match response.id == 'USR-001' # approved user id");
      List<io.karatelabs.ext.testflow.core.ValidationIssue> issues =
         RestApiChannel.candidatePolicyIssues(ApiFixtures.approvedCase(),
            ApiFixtures.channelContext(), ApiFixtures.defaultPolicy(), source);
      assertTrue(issues.toString(), issues.isEmpty());
      assertTrue(new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(), FeatureSource.of(source)).passed());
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
