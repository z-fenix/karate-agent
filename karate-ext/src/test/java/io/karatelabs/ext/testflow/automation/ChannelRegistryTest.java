package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class ChannelRegistryTest {

   @Rule
   public TemporaryFolder temporaryFolder = new TemporaryFolder();

   @Test
   public void unsupportedNativeMobileRemainsDeferredInsteadOfUsingDesktopWeb() {
      ChannelAssignment assignment = new ChannelRegistry(List.of())
         .route(List.of(AutomationFixtures.nativeMobileCase())).get(0);

      assertEquals("deferred-mobile", assignment.blockReason());
      assertEquals("not_implemented", assignment.manifest().automationStatus());
      assertNull(assignment.channel());
   }

   @Test
   public void eagerDesktopWebCannotSubstituteForNativeMobile() {
      ChannelAssignment assignment = new ChannelRegistry(
         List.of(AutomationFixtures.overEagerWebChannel()))
         .route(List.of(AutomationFixtures.nativeMobileCase())).get(0);

      assertEquals("deferred-mobile", assignment.blockReason());
      assertNull(assignment.channel());
      assertEquals("not_implemented", assignment.manifest().automationStatus());
   }

   @Test
   public void routesApprovedCasesByProtocolAndSurfaceOnly() {
      List<ChannelAssignment> assignments = new ChannelRegistry(
         List.of(AutomationFixtures.apiChannel(), AutomationFixtures.webChannel()))
         .route(List.of(AutomationFixtures.formalApiCase(), AutomationFixtures.webCase()));

      assertEquals(2, assignments.size());
      assertEquals("rest-api", assignments.get(0).channel().id());
      assertEquals("web-browser", assignments.get(1).channel().id());
      assertNull(assignments.get(0).blockReason());
      assertNull(assignments.get(1).blockReason());
      assertEquals("USR-001", assignments.get(0).manifest().caseId());
      assertEquals("WEB-001", assignments.get(1).manifest().caseId());
      assertTrue(assignments.get(0).manifest().approvedCaseDigest()
         .matches("[0-9a-f]{64}"));
   }

   @Test
   public void routingBaselinesValidateWithoutFabricatingSourceEvidenceOrStatus() {
      List<ChannelAssignment> assignments = new ChannelRegistry(
         List.of(AutomationFixtures.apiChannel(), AutomationFixtures.webChannel()))
         .route(List.of(AutomationFixtures.formalApiCase(), AutomationFixtures.webCase(),
            AutomationFixtures.nativeMobileCase(), AutomationFixtures.performanceCase(),
            AutomationFixtures.grpcCase(), AutomationFixtures.candidateCase()));

      AutomationManifestValidator validator = new AutomationManifestValidator();
      for (ChannelAssignment assignment : assignments) {
         AutomationManifest manifest = assignment.manifest();
         assertEquals(assignment.testCase().caseId() + ": "
               + validator.validate(manifest), List.of(), validator.validate(manifest));
         assertTrue(manifest.scriptRef().isBlank());
         assertTrue(manifest.sourceDigest().isBlank());
         assertTrue(manifest.evidenceRef().isBlank());
         assertTrue(manifest.authoringRunIds().isEmpty());
         assertEquals(AutomationManifest.NOT_IMPLEMENTED, manifest.automationStatus());
         assertEquals(AutomationManifest.NOT_VALIDATED, manifest.technicalValidation());
      }
   }

   @Test
   public void wrongProtocolOrSurfaceDoesNotRouteToEitherChannel() {
      ChannelAssignment assignment = new ChannelRegistry(
         List.of(AutomationFixtures.apiChannel(), AutomationFixtures.webChannel()))
         .route(List.of(AutomationFixtures.mismatchedCase())).get(0);

      assertEquals("unknown-channel", assignment.blockReason());
      assertNull(assignment.channel());
   }

   @Test
   public void routingRejectsBlockedOrNoAutomationCandidateEvenForFormalCases() {
      List<ChannelAssignment> assignments = new ChannelRegistry(
         List.of(AutomationFixtures.apiChannel(), AutomationFixtures.webChannel()))
         .route(List.of(
            AutomationFixtures.withAutomationCandidate(AutomationFixtures.webCase(), "blocked"),
            AutomationFixtures.withAutomationCandidate(AutomationFixtures.formalApiCase(), "no")));

      assertEquals("automation-candidate-blocked", assignments.get(0).blockReason());
      assertNull(assignments.get(0).channel());
      assertEquals("automation-candidate-no", assignments.get(1).blockReason());
      assertNull(assignments.get(1).channel());
   }

   @Test
   public void routingRequiresExplicitAutomationCandidateYes() {
      ChannelRegistry registry = new ChannelRegistry(List.of(AutomationFixtures.webChannel()));
      for (String candidate : List.of("unassessed", "maybe", "")) {
         ChannelAssignment assignment = registry.route(List.of(
            AutomationFixtures.withAutomationCandidate(AutomationFixtures.webCase(), candidate)))
            .get(0);
         assertEquals(candidate, "automation-candidate-not-yes", assignment.blockReason());
         assertNull(assignment.channel());
      }

      ChannelAssignment missing = registry.route(List.of(
         AutomationFixtures.withoutAutomationCandidate(AutomationFixtures.webCase()))).get(0);
      assertEquals("automation-candidate-not-yes", missing.blockReason());
      assertNull(missing.channel());

      ChannelAssignment approved = registry.route(List.of(
         AutomationFixtures.withAutomationCandidate(AutomationFixtures.webCase(), "yes"))).get(0);
      assertEquals("web-browser", approved.channel().id());
      assertNull(approved.blockReason());
   }

   @Test
   public void unknownChannelIsBlockedInsteadOfSilentlySubstituted() {
      ChannelAssignment assignment = new ChannelRegistry(
         List.of(AutomationFixtures.apiChannel(), AutomationFixtures.webChannel()))
         .route(List.of(AutomationFixtures.grpcCase())).get(0);

      assertEquals("unknown-channel", assignment.blockReason());
      assertNull(assignment.channel());
      assertEquals("not_implemented", assignment.manifest().automationStatus());
   }

   @Test
   public void performanceWithoutApprovedChannelRemainsNotMeasured() {
      ChannelAssignment assignment = new ChannelRegistry(
         List.of(AutomationFixtures.apiChannel(), AutomationFixtures.webChannel()))
         .route(List.of(AutomationFixtures.performanceCase())).get(0);

      assertEquals("notMeasured", assignment.blockReason());
      assertNull(assignment.channel());
      assertEquals("not_implemented", assignment.manifest().automationStatus());
      assertTrue(assignment.manifest().limitations().stream()
         .anyMatch(value -> value.contains("notMeasured")));
   }

   @Test
   public void eagerDesktopWebCannotSubstituteForPerformance() {
      ChannelAssignment assignment = new ChannelRegistry(
         List.of(AutomationFixtures.overEagerWebChannel()))
         .route(List.of(AutomationFixtures.performanceCase())).get(0);

      assertEquals("notMeasured", assignment.blockReason());
      assertNull(assignment.channel());
      assertEquals(AutomationManifest.NOT_IMPLEMENTED,
         assignment.manifest().automationStatus());
   }

   @Test
   public void candidateCasesAreNotAuthorizedByRouting() {
      ChannelAssignment assignment = new ChannelRegistry(
         List.of(AutomationFixtures.apiChannel()))
         .route(List.of(AutomationFixtures.candidateCase())).get(0);

      assertEquals("not-approved", assignment.blockReason());
      assertNull(assignment.channel());
      assertEquals("not_implemented", assignment.manifest().automationStatus());
   }

   @Test
   public void duplicateChannelIdsAreRejected() {
      assertThrows(IllegalArgumentException.class, () -> new ChannelRegistry(
         List.of(AutomationFixtures.apiChannel(), AutomationFixtures.apiChannel())));
   }

   @Test
   public void authoringContextCarriesExactTCaseAuthorization() throws IOException {
      Workspace workspace = Workspace.create(temporaryFolder.getRoot().toPath(), "flow-1");
      CanonicalCase testCase = AutomationFixtures.formalApiCase();
      String digest = AutomationManifest.caseDigest(testCase);

      AuthoringContext context = new AuthoringContext(workspace,
         AutomationFixtures.casesApproval(), List.of(testCase.caseId()),
         AutomationFixtures.executionPolicy(), testCase, digest, ChannelContext.empty());

      assertEquals(workspace, context.workspace());
      assertEquals(AutomationFixtures.casesApproval(), context.approval());
      assertEquals(testCase, context.testCase());
      assertEquals(digest, context.approvedCaseDigest());

      assertThrows(IllegalArgumentException.class, () -> new AuthoringContext(workspace,
         AutomationFixtures.casesApproval(), List.of(testCase.caseId()),
         AutomationFixtures.executionPolicy(), testCase, "d".repeat(64), ChannelContext.empty()));
      assertThrows(IllegalArgumentException.class, () -> new AuthoringContext(workspace,
         AutomationFixtures.casesApproval(), List.of("OTHER-001"),
         AutomationFixtures.executionPolicy(), testCase, digest, ChannelContext.empty()));
      assertThrows(IllegalArgumentException.class, () -> new AuthoringContext(workspace,
         AutomationFixtures.requirementsApproval(), List.of(testCase.caseId()),
         AutomationFixtures.executionPolicy(), testCase, digest, ChannelContext.empty()));
      assertThrows(IllegalArgumentException.class, () -> new AuthoringContext(workspace,
         AutomationFixtures.casesApproval(), List.of(testCase.caseId()),
         AutomationFixtures.executionPolicy(), AutomationFixtures.candidateCase(),
         AutomationManifest.caseDigest(AutomationFixtures.candidateCase()),
         ChannelContext.empty()));
   }

   @Test
   public void authoringContextRejectsNonFormalCaseEvenWhenItIsInTheSelection() throws IOException {
      Workspace workspace = Workspace.create(temporaryFolder.getRoot().toPath(), "flow-2");
      CanonicalCase candidate = AutomationFixtures.candidateCase();

      IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
         () -> new AuthoringContext(workspace, AutomationFixtures.casesApproval(),
            List.of(candidate.caseId()), AutomationFixtures.executionPolicy(), candidate,
            AutomationManifest.caseDigest(candidate), ChannelContext.empty()));
      assertTrue(thrown.getMessage(), thrown.getMessage().contains("formal"));
   }

   @Test
   public void authoringContextRejectsBlockedOrNoAutomationCandidate() throws IOException {
      Workspace workspace = Workspace.create(temporaryFolder.getRoot().toPath(), "flow-3");

      for (String candidate : List.of("blocked", "no")) {
         CanonicalCase testCase = AutomationFixtures.withAutomationCandidate(
            AutomationFixtures.formalApiCase(), candidate);
         IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
            () -> new AuthoringContext(workspace, AutomationFixtures.casesApproval(),
               List.of(testCase.caseId()), AutomationFixtures.executionPolicy(), testCase,
               AutomationManifest.caseDigest(testCase), ChannelContext.empty()));
         assertTrue(thrown.getMessage(), thrown.getMessage().contains("automation.candidate"));
      }
   }

   @Test
   public void channelContextCarriesSecretReferencesAndExplicitExtensionAvailability() {
      ChannelContext context = ChannelContext.of(Map.of("proto", "payment.proto"),
         Map.of("baseUrl", "https://staging.example.test"), Set.of("grpc"),
         List.of("secret://qa/user"));

      assertTrue(context.extensionAvailable("grpc"));
      assertFalse(context.extensionAvailable("kafka"));
      assertTrue(context.extensionAvailable(""));
      assertTrue(context.protocolAssets().containsKey("proto"));
      assertThrows(IllegalArgumentException.class, () -> ChannelContext.of(Map.of(), Map.of(),
         Set.of(), List.of("Bearer sk-live-raw-secret")));
   }

   @Test
   public void authoringContextRequiresExplicitAutomationCandidateYes() throws IOException {
      Workspace workspace = Workspace.create(temporaryFolder.getRoot().toPath(), "flow-4");

      for (CanonicalCase testCase : List.of(
         AutomationFixtures.withAutomationCandidate(AutomationFixtures.formalApiCase(),
            "unassessed"),
         AutomationFixtures.withAutomationCandidate(AutomationFixtures.formalApiCase(), "maybe"),
         AutomationFixtures.withAutomationCandidate(AutomationFixtures.formalApiCase(), ""),
         AutomationFixtures.withoutAutomationCandidate(AutomationFixtures.formalApiCase()))) {
         IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
            () -> new AuthoringContext(workspace, AutomationFixtures.casesApproval(),
               List.of(testCase.caseId()), AutomationFixtures.executionPolicy(), testCase,
               AutomationManifest.caseDigest(testCase), ChannelContext.empty()));
         assertTrue(thrown.getMessage(), thrown.getMessage().contains("automation.candidate"));
      }

      CanonicalCase approved = AutomationFixtures.withAutomationCandidate(
         AutomationFixtures.formalApiCase(), "yes");
      AuthoringContext context = new AuthoringContext(workspace,
         AutomationFixtures.casesApproval(), List.of(approved.caseId()),
         AutomationFixtures.executionPolicy(), approved,
         AutomationManifest.caseDigest(approved), ChannelContext.empty());
      assertEquals(approved, context.testCase());
   }

   @Test
   public void channelContextAcceptsOnlyExplicitSecretReferences() {
      assertEquals(ChannelContext.of(Map.of(), Map.of(), Set.of(),
            List.of("secret://qa/user")).secretReferences(),
         List.of("secret://qa/user"));

      for (String raw : List.of(
         "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.c2lnbmF0dXJl",
         "sk-live-abc123",
         "AKIAIOSFODNN7EXAMPLE",
         "ghp_abcdefghijklmnopqrstuvwxyz0123456789",
         "Bearer abc.def.ghi")) {
         assertThrows(raw, IllegalArgumentException.class,
            () -> ChannelContext.of(Map.of(), Map.of(), Set.of(), List.of(raw)));
      }

      assertThrows(IllegalArgumentException.class, () -> ChannelContext.of(
         Map.of("auth", Map.of("apiKey", "abc12345")), Map.of(), Set.of(), List.of()));
      assertThrows(IllegalArgumentException.class, () -> ChannelContext.of(Map.of(),
         Map.of("headers", List.of("Bearer abc.def.ghi")), Set.of(), List.of()));
      assertThrows(IllegalArgumentException.class, () -> ChannelContext.of(
         Map.of("nested", Map.of("password", "hunter2")), Map.of(), Set.of(), List.of()));
   }

   @Test
   public void channelContextDeepFreezesSuppliedAssetsAndReferenceLists() {
      Map<String, Object> nested = new LinkedHashMap<>();
      List<Object> nestedList = new ArrayList<>(List.of("visible-value"));
      nested.put("items", nestedList);
      Map<String, Object> assets = new LinkedHashMap<>();
      assets.put("nested", nested);
      Set<String> extensions = new LinkedHashSet<>(Set.of("grpc"));
      List<String> references = new ArrayList<>(List.of("secret://qa/user"));

      ChannelContext context = ChannelContext.of(assets, Map.of(), extensions, references);

      assets.put("late", "mutation");
      nested.put("late", "mutation");
      nestedList.add("late");
      extensions.add("kafka");
      references.add("secret://other/user");

      assertFalse(context.protocolAssets().containsKey("late"));
      Map<?, ?> frozenNested = (Map<?, ?>) context.protocolAssets().get("nested");
      assertFalse(frozenNested.containsKey("late"));
      assertEquals(List.of("visible-value"), frozenNested.get("items"));
      assertFalse(context.availableExtensions().contains("kafka"));
      assertEquals(List.of("secret://qa/user"), context.secretReferences());

      assertThrows(UnsupportedOperationException.class,
         () -> context.protocolAssets().put("x", "y"));
      assertThrows(UnsupportedOperationException.class,
         () -> context.secretReferences().add("secret://x/y"));
      assertThrows(UnsupportedOperationException.class,
         () -> context.availableExtensions().add("kafka"));
   }

   @Test
   public void capabilitiesReflectRequiredExtensionAvailability() {
      AutomationChannel grpc = AutomationFixtures.grpcChannelRequiringExtension();
      ChannelCapabilities missing = grpc.capabilities(ChannelContext.empty());
      assertFalse(missing.extensionAvailable());
      assertFalse(missing.readyForExecution());
      assertTrue(missing.authoring());

      ChannelCapabilities available = grpc.capabilities(ChannelContext.of(Map.of(), Map.of(),
         Set.of("grpc"), List.of()));
      assertTrue(available.extensionAvailable());
      assertTrue(available.readyForExecution());
      assertEquals("grpc", available.protocol());
      assertEquals(List.of("grpc"), available.surfaces());
   }

   @Test
   public void authoringResultArtifactsAreImmutable() {
      ArtifactRef artifact = new ArtifactRef("automation/features/USR-001.feature",
         AutomationFixtures.ARTIFACT_SHA, 42);
      AuthoringResult result = new AuthoringResult(AutomationFixtures.valid(),
         List.of(artifact), false, "yes");
      assertEquals(List.of(artifact), result.artifacts());
      assertThrows(UnsupportedOperationException.class,
         () -> result.artifacts().add(artifact));
   }
}
