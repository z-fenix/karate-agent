package io.karatelabs.ext.testflow.repair;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.List;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Protected repair guard tests. The guard is a pure, conservative source diff: it allows only
 * setup, navigation, locator, synchronization and environment-reference edits and rejects every
 * change to approved expectations, requirement anchors, assertion identity/strength, scenario or
 * case ids and the approved execution policy.
 */
public class RepairGuardTest {

   private final RepairGuard guard = new RepairGuard();

   @Test
   public void repairCannotChangeExpectationRequirementOrAssertionIdentity() {
      List<String> codes = codes(guard.validate(RepairFixtures.context(),
         RepairFixtures.before(), RepairFixtures.afterWeakeningAssertionAndReq()));
      assertTrue(codes.contains("approved-expectation.changed"));
      assertTrue(codes.contains("requirement-anchor.changed"));
      assertTrue(codes.contains("assertion-identity.changed"));
   }

   @Test
   public void setupOnlyRestChangeIsAllowed() {
      assertTrue(codes(guard.validate(RepairFixtures.context(), RepairFixtures.before(),
         RepairFixtures.afterSetupOnlyChange())).isEmpty());
   }

   @Test
   public void setupVariableNamesDoNotLeakIntoProtectedExpectations() {
      byte[] after = RepairFixtures.text(
         io.karatelabs.ext.testflow.automation.api.ApiFixtures.approvedFeature().text().replace(
            "    * method get\n", "    * def setup_a = 'ready'\n    * method get\n"));
      assertTrue(codes(guard.validate(RepairFixtures.context(), RepairFixtures.before(), after))
         .isEmpty());
   }

   @Test
   public void webLocatorFixIsAllowed() {
      assertTrue(codes(guard.validate(RepairFixtures.webContext(),
         RepairFixtures.webBefore(), RepairFixtures.webAfterLocatorFix())).isEmpty());
   }

   @Test
   public void approvedRequestLiteralsCannotChange() {
      for (byte[] after : List.of(RepairFixtures.afterMethodChange(),
         RepairFixtures.afterPathChange(), RepairFixtures.afterRequestLiteralChange(),
         RepairFixtures.afterStatusChange())) {
         assertTrue(codes(guard.validate(RepairFixtures.context(), RepairFixtures.before(),
            after)).contains("approved-expectation.changed"));
      }
   }

   @Test
   public void webExpectedTextCannotChange() {
      assertTrue(codes(guard.validate(RepairFixtures.webContext(),
         RepairFixtures.webBefore(), RepairFixtures.webAfterExpectedChange()))
         .contains("approved-expectation.changed"));
   }

   @Test
   public void webRequirementAnchorDriftIsRejected() {
      assertTrue(codes(guard.validate(RepairFixtures.webContext(),
         RepairFixtures.webBefore(), RepairFixtures.webAfterReqDrift()))
         .contains("requirement-anchor.changed"));
   }

   @Test
   public void webAssertionIdentityDriftIsRejected() {
      assertTrue(codes(guard.validate(RepairFixtures.webContext(),
         RepairFixtures.webBefore(), RepairFixtures.webAfterAssertionDrop()))
         .contains("assertion-identity.changed"));
   }

   @Test
   public void webTitleCaseIdDeletionOrChangeIsRejected() {
      byte[] deleted = RepairFixtures.text(
         io.karatelabs.ext.testflow.automation.web.WebFixtures.directCheckSource()
            .replace("// @title: WEB-001 订单详情\n", ""));
      assertTrue(codes(guard.validate(RepairFixtures.webContext(),
         RepairFixtures.webBefore(), deleted)).contains("case-id.changed"));

      byte[] changed = RepairFixtures.text(
         io.karatelabs.ext.testflow.automation.web.WebFixtures.directCheckSource()
            .replace("WEB-001 订单详情", "WEB-999 订单详情"));
      assertTrue(codes(guard.validate(RepairFixtures.webContext(),
         RepairFixtures.webBefore(), changed)).contains("case-id.changed"));
   }

   @Test
   public void webInvalidUtf8OrUnrecognizedStatementIsRejected() {
      byte[] invalidUtf8 = new byte[]{(byte) 0x2F, (byte) 0x2F, (byte) 0xC3, (byte) 0x28};
      assertTrue(codes(guard.validate(RepairFixtures.webContext(),
         RepairFixtures.webBefore(), invalidUtf8)).contains("source.after.unparseable"));

      byte[] unknown = RepairFixtures.text(
         io.karatelabs.ext.testflow.automation.web.WebFixtures.directCheckSource()
            + "var unexpected = 1;\n");
      assertTrue(codes(guard.validate(RepairFixtures.webContext(),
         RepairFixtures.webBefore(), unknown)).contains("source.after.unparseable"));
   }

   @Test
   public void webMalformedAllowedPrefixStatementsAreRejected() {
      String base = io.karatelabs.ext.testflow.automation.web.WebFixtures.directCheckSource();
      for (String malformed : List.of(
         "bot.go(\"",
         "bot.wait(\"#order-status\"",
         "bot.act(\"#order-status\", \"click\"",
         "Robot.step(\"Reached approved page\", \"pass\"",
         "bot.screenshot(\"ASSERT-001 WEB-001\"")) {
         byte[] after = RepairFixtures.text(base + malformed + "\n");
         assertTrue("malformed statement must fail closed: " + malformed,
            codes(guard.validate(RepairFixtures.webContext(), RepairFixtures.webBefore(), after))
               .contains("source.after.unparseable"));
      }
   }

   @Test
   public void weakeningDiffAlsoFlagsLoosenedAssertions() {
      List<String> codes = codes(guard.validate(RepairFixtures.context(),
         RepairFixtures.before(), RepairFixtures.afterWeakeningAssertionAndReq()));
      assertTrue(codes.contains("assertion-strength.changed"));
   }

   @Test
   public void targetOutsideApprovedExecutionPolicyIsRejected() {
      assertTrue(codes(guard.validate(RepairFixtures.webContext(),
         RepairFixtures.webBefore(), RepairFixtures.webAfterPolicyViolation()))
         .contains("execution-policy.changed"));
   }

   @Test
   public void unparseableOrStaleSourceFailsClosed() {
      assertTrue(codes(guard.validate(RepairFixtures.context(), RepairFixtures.before(),
         RepairFixtures.unparseable())).contains("source.after.unparseable"));

      RepairContext stale = new RepairContext(RepairFixtures.REST_CASE_ID,
         RepairFixtures.REST_SCRIPT_REF, RepairContext.REST_API, "authoring",
         io.karatelabs.ext.testflow.diagnosis.FailureClassification.AUTOMATION_DEFECT,
         List.of(RepairFixtures.REST_SCENARIO), RepairFixtures.REST_ASSERTIONS,
         RepairFixtures.REST_CRITERIA,
         io.karatelabs.ext.testflow.automation.AutomationManifest.caseDigest(
            io.karatelabs.ext.testflow.automation.api.ApiFixtures.approvedCase()),
         "f".repeat(64),
         io.karatelabs.ext.testflow.automation.api.ApiFixtures.defaultPolicy());
      assertTrue(codes(guard.validate(stale, RepairFixtures.before(),
         RepairFixtures.afterSetupOnlyChange())).contains("source.before-digest.changed"));
   }

   @Test
   public void unknownChannelAndMissingBytesFailClosed() {
      RepairContext unknown = new RepairContext(RepairFixtures.REST_CASE_ID,
         RepairFixtures.REST_SCRIPT_REF, "native-mobile", "authoring",
         io.karatelabs.ext.testflow.diagnosis.FailureClassification.AUTOMATION_DEFECT,
         List.of(RepairFixtures.REST_SCENARIO), RepairFixtures.REST_ASSERTIONS,
         RepairFixtures.REST_CRITERIA,
         io.karatelabs.ext.testflow.automation.AutomationManifest.caseDigest(
            io.karatelabs.ext.testflow.automation.api.ApiFixtures.approvedCase()),
         io.karatelabs.ext.common.Sha256.a(RepairFixtures.before()),
         io.karatelabs.ext.testflow.automation.api.ApiFixtures.defaultPolicy());
      assertTrue(codes(guard.validate(unknown, RepairFixtures.before(),
         RepairFixtures.afterSetupOnlyChange())).contains("channel.unsupported"));
      assertFalse(codes(guard.validate(unknown, null, null)).isEmpty());
   }

   public static List<String> codes(List<ValidationIssue> issues) {
      return issues.stream().map(ValidationIssue::code).toList();
   }
}
