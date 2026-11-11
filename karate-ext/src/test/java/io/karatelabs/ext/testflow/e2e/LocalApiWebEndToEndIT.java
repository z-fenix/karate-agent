package io.karatelabs.ext.testflow.e2e;

import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.common.Sha256;
import java.nio.file.Files;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

/** Opt-in acceptance, not a live-model evaluation. No alternate post-T executor is supplied. */
public class LocalApiWebEndToEndIT {

   @Before
   public void explicitOptIn() {
      Assume.assumeTrue("explicit local acceptance opt-in", Boolean.parseBoolean(
         System.getProperty("TEST_FLOW_E2E", System.getenv("TEST_FLOW_E2E"))));
   }

   @Test
   public void approvedDocumentFlowsUnattendedAfterTwoGatesToRealApiAndWebEvidence() throws Exception {
      try (FlowProbe flow = FlowProbe.open("main-api-web")) {
         flow.start();
         assertEquals(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL, flow.state());
         flow.assertNoExecution();
         flow.assertDesignRefusedWithoutR();
         flow.assertP0BlocksApproval();
         flow.resolveAndConfirmP0();
         flow.approveR();
         flow.designAndAudit();
         flow.assertRevisionRefusedWithoutHuman();
         flow.reviseAsReviewer();
         flow.assertNoExecution();
         flow.assertAuthoringRefusedWithoutT();
         flow.approveT();
         flow.assertBrowserLaunchPreconditions();
         FlowResult result = flow.resumeToCompletionWithoutFurtherHumanAction();
         assertEquals("Post-T production resume must author, independently verify/formally execute, "
            + "diagnose and export the approved API + desktop Web scope; see retained summary.json",
            TestFlowState.COMPLETED, result.state());
         result.assertActualApiWebAcceptance();
         flow.recordMeasuredAcceptance();
      }
   }

   @Test
   public void inaccessibleOwnedBrowserStartupCleansOnlyItsPartialProfile() throws Exception {
      io.karatelabs.ext.testflow.automation.web.OwnedBrowserSafetyTest.assertPartialStartupCleanup(
         java.nio.file.Path.of("target/test-flow-e2e/browser-startup", "run-" + java.util.UUID.randomUUID()).toAbsolutePath());
   }

   @Test
   public void ownedBrowserCloseSettlesItsHelpersBeforeRemovingTheProfile() throws Exception {
      io.karatelabs.ext.testflow.automation.web.OwnedBrowserSafetyTest.assertOwnedClose(
         java.nio.file.Path.of("target/test-flow-e2e/browser-close", "run-" + java.util.UUID.randomUUID()).toAbsolutePath());
   }

   @Test
   public void changedRequirementsInvalidateBothGatesWithoutRewritingImmutableApprovals() throws Exception {
      assertDefinitionInvalidation(true);
   }

   @Test
   public void changedCasesInvalidateOnlyTWithoutRewritingImmutableApprovals() throws Exception {
      assertDefinitionInvalidation(false);
   }

   private void assertDefinitionInvalidation(boolean requirementsChanged) throws Exception {
      try (FlowProbe flow = FlowProbe.open(requirementsChanged ? "r-invalidation" : "t-invalidation")) {
         flow.start();
         flow.resolveAndConfirmP0();
         flow.approveR();
         flow.designAndAudit();
         flow.reviseAsReviewer();
         flow.approveT();
         var r = flow.service.approvals().requirementsApproval(FlowProbe.FLOW_ID);
         var t = flow.service.approvals().casesApproval(FlowProbe.FLOW_ID);
         String rSnapshot = Sha256.a(Files.readAllBytes(flow.workspace().resolve(r.snapshot().path())));
         String tSnapshot = Sha256.a(Files.readAllBytes(flow.workspace().resolve(t.snapshot().path())));
         var changed = flow.workspace().resolve(requirementsChanged ? "requirements/ledger.md" : "design/canonical-cases.json");
         Files.writeString(changed, Files.readString(changed).replace(
            requirementsChanged ? "total 5" : "Zero lower boundary, reviewed",
            requirementsChanged ? "total 6" : "Changed without T authorization"));
         assertEquals("APPROVAL_REQUIRED", flow.call("resume", FlowProbe.FLOW_ID).get("code"));
         assertEquals(requirementsChanged ? TestFlowState.CLARIFYING : TestFlowState.AUDITING, flow.state());
         assertEquals(!requirementsChanged, flow.service.status(FlowProbe.FLOW_ID).requirementsApprovalCurrent());
         assertFalse(flow.service.status(FlowProbe.FLOW_ID).casesApprovalCurrent());
         assertEquals(rSnapshot, Sha256.a(Files.readAllBytes(flow.workspace().resolve(r.snapshot().path()))));
         assertEquals(tSnapshot, Sha256.a(Files.readAllBytes(flow.workspace().resolve(t.snapshot().path()))));
         flow.assertNoExecution();
      }
   }
}
