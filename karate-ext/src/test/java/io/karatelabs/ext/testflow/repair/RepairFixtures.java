package io.karatelabs.ext.testflow.repair;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.automation.web.WebFixtures;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.diagnosis.FailureClassification;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Deterministic protected-repair fixtures.
 *
 * <p>REST fixtures reuse the approved restricted {@code .feature} and desktop Web fixtures reuse
 * the deterministic approved {@code checks/*.js}. No fixture starts a runner, browser, model,
 * network socket, tracker or database.</p>
 */
public final class RepairFixtures {

   public static final String REST_CASE_ID = ApiFixtures.CASE_ID;
   public static final String REST_SCRIPT_REF = "automation/features/USR-001.feature";
   public static final String REST_SCENARIO = "USR-001-main";
   public static final List<String> REST_ASSERTIONS = List.of(
      "USR-001-A1", "USR-001-A2", "USR-001-A3", "USR-001-A4");
   public static final List<String> REST_CRITERIA =
      List.of(ApiFixtures.CRITERION_1, ApiFixtures.CRITERION_2);

   public static final String WEB_CASE_ID = WebFixtures.CASE_ID;
   public static final String WEB_SCRIPT_REF = "automation/checks/WEB-001.js";
   public static final String WEB_SCENARIO = WebFixtures.SCENARIO_ID;
   public static final List<String> WEB_ASSERTIONS =
      List.of(WebFixtures.ASSERTION_1, WebFixtures.ASSERTION_2);
   public static final List<String> WEB_CRITERIA =
      List.of(WebFixtures.CRITERION_1, WebFixtures.CRITERION_2);

   private RepairFixtures() {
   }

   // ---- REST bytes ----

   public static byte[] before() {
      return ApiFixtures.approvedFeature().bytes();
   }

   public static byte[] afterSetupOnlyChange() {
      return text(ApiFixtures.approvedFeature().text().replace(
         "    * method get\n", "    * def waitUntil = 'ready'\n    * method get\n"));
   }

   public static byte[] afterWeakeningAssertionAndReq() {
      return text(ApiFixtures.approvedFeature().text()
         .replace(" @assertion=USR-001-A4", "")
         .replace("@req=REQ-001/criterion-2", "@req=REQ-001/criterion-3")
         .replace("match response.id == 'USR-001'", "match response.id == '#notnull'"));
   }

   public static byte[] afterMethodChange() {
      return text(ApiFixtures.approvedFeature().text().replace(
         "    * method get\n", "    * method post\n"));
   }

   public static byte[] afterPathChange() {
      return text(ApiFixtures.approvedFeature().text().replace(
         "/api/users/USR-001", "/api/users/USR-002"));
   }

   public static byte[] afterRequestLiteralChange() {
      return text(ApiFixtures.approvedFeature().text().replace(
         "{\"name\":\"alice\"}", "{\"name\":\"bob\"}"));
   }

   public static byte[] afterStatusChange() {
      return text(ApiFixtures.approvedFeature().text().replace(
         "    * status 200\n", "    * status 202\n"));
   }

   public static byte[] unparseable() {
      // Invalid UTF-8 makes the restricted feature source non-editable, so repair fails closed.
      return new byte[]{(byte) 0xC3, (byte) 0x28, (byte) 0xA0, (byte) 0xA1};
   }

   // ---- Web bytes ----

   public static byte[] webBefore() {
      return text(WebFixtures.directCheckSource());
   }

   public static byte[] webAfterLocatorFix() {
      return text(WebFixtures.directCheckSource().replace(
         WebFixtures.LOCATOR_1, "[data-testid=order-status]"));
   }

   public static byte[] webAfterExpectedChange() {
      return text(WebFixtures.directCheckSource().replace(
         "\"" + WebFixtures.EXPECTED_1 + "\"", "\"Refunded\""));
   }

   public static byte[] webAfterReqDrift() {
      return text(WebFixtures.directCheckSource().replace(
         WebFixtures.CRITERION_1, "REQ-002/criterion-9"));
   }

   public static byte[] webAfterAssertionDrop() {
      return text(WebFixtures.directCheckSource().replace(
         WebFixtures.ASSERTION_1 + ", " + WebFixtures.ASSERTION_2,
         WebFixtures.ASSERTION_1));
   }

   public static byte[] webAfterPolicyViolation() {
      return text(WebFixtures.directCheckSource().replace(
         "https://app.example.test/orders/ORD-001",
         "https://evil.example.test/orders/ORD-001"));
   }

   // ---- contexts ----

   public static RepairContext context() {
      return context(FailureClassification.AUTOMATION_DEFECT);
   }

   public static RepairContext context(FailureClassification classification) {
      return new RepairContext(REST_CASE_ID, REST_SCRIPT_REF, RepairContext.REST_API,
         "authoring", classification, List.of(REST_SCENARIO), REST_ASSERTIONS, REST_CRITERIA,
         AutomationManifest.caseDigest(ApiFixtures.approvedCase()),
         Sha256.a(before()), ApiFixtures.defaultPolicy());
   }

   public static RepairContext contextWithPhase(FailureClassification classification,
                                                 String phase) {
      return new RepairContext(REST_CASE_ID, REST_SCRIPT_REF, RepairContext.REST_API, phase,
         classification, List.of(REST_SCENARIO), REST_ASSERTIONS, REST_CRITERIA,
         AutomationManifest.caseDigest(ApiFixtures.approvedCase()),
         Sha256.a(before()), ApiFixtures.defaultPolicy());
   }

   public static RepairContext contextWithPolicy(int maxRepairs) {
      return new RepairContext(REST_CASE_ID, REST_SCRIPT_REF, RepairContext.REST_API,
         "authoring", FailureClassification.AUTOMATION_DEFECT, List.of(REST_SCENARIO),
         REST_ASSERTIONS, REST_CRITERIA,
         AutomationManifest.caseDigest(ApiFixtures.approvedCase()),
         Sha256.a(before()), ApiFixtures.defaultPolicy().withMaxRepairs(maxRepairs));
   }

   public static RepairContext webContext() {
      return new RepairContext(WEB_CASE_ID, WEB_SCRIPT_REF, RepairContext.WEB_BROWSER,
         "authoring", FailureClassification.AUTOMATION_DEFECT, List.of(WEB_SCENARIO),
         WEB_ASSERTIONS, WEB_CRITERIA,
         AutomationManifest.caseDigest(WebFixtures.approvedCase()),
         Sha256.a(webBefore()), WebFixtures.defaultPolicy());
   }

   public static CaseApprovalRequest.ExecutionPolicy policyWithRepairs(int maxRepairs) {
      return ApiFixtures.defaultPolicy().withMaxRepairs(maxRepairs);
   }

   public static byte[] text(String value) {
      return value.getBytes(StandardCharsets.UTF_8);
   }

   /** Canonical JSON for the persisted-attempt assertions. */
   public static Object json(byte[] bytes) {
      return Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
   }
}
