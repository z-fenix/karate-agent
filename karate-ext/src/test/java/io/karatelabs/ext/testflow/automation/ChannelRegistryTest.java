package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.io.IOException;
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
