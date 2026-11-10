package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic fixtures shared by the automation-contract tests. They are intentionally built
 * from real {@link CanonicalCase} values so routing and manifest tests exercise the same approved
 * case vocabulary used by Plan 02.
 */
public final class AutomationFixtures {

   public static final String APPROVAL_SHA = "b".repeat(64);
   public static final String SOURCE_SHA = "c".repeat(64);
   public static final String ARTIFACT_SHA = "e".repeat(64);

   private AutomationFixtures() {
   }

   // ---- approved cases ----

   public static CanonicalCase formalApiCase() {
      return formalCase("USR-001", "用户", "api", "rest", "api", "user-service", "TP-API-001");
   }

   public static CanonicalCase webCase() {
      return formalCase("WEB-001", "订单", "ui", "web", "web", "order-web", "TP-WEB-001");
   }

   public static CanonicalCase nativeMobileCase() {
      return formalCase("MOB-001", "订单", "functional", "appium", "mobile", "ios-order-app",
         "TP-MOB-001", "blocked", "Native mobile channel is deferred; a desktop browser is not "
            + "mobile coverage");
   }

   public static CanonicalCase performanceCase() {
      return formalCase("PERF-001", "登录", "performance", "http", "api", "login-service",
         "TP-PERF-001", "blocked", "No approved performance engine; keep notMeasured");
   }

   public static CanonicalCase grpcCase() {
      return formalCase("GRPC-001", "支付", "api", "grpc", "grpc", "payment-service",
         "TP-GRPC-001");
   }

   /** Formal API case whose approved surface is Web: it must not borrow either channel. */
   public static CanonicalCase mismatchedCase() {
      return formalCase("MIS-001", "订单", "api", "rest", "web", "order-service",
         "TP-MIS-001");
   }

   public static CanonicalCase candidateCase() {
      return new CanonicalCase("CAND-001", "订单", "候选退款规则", "", "1. 提交退款", "1. 返回结果",
         "P1", "未执行", CanonicalCase.CANDIDATE, "退款阈值等待产品确认",
         metadata("functional", "rest", "api", "order-service", "TP-CAND-001", "unassessed",
            "none", "not_implemented", "candidate case is not approved"));
   }

   public static CanonicalCase formalCase(String caseId, String module, String caseType,
                                          String protocol, String surface, String target,
                                          String testPointId) {
      return formalCase(caseId, module, caseType, protocol, surface, target, testPointId,
         "yes", "fixture formal case is authorized for automation");
   }

   private static CanonicalCase formalCase(String caseId, String module, String caseType,
                                           String protocol, String surface, String target,
                                           String testPointId, String candidate, String reason) {
      String layer = switch (caseType) {
         case "api" -> "api";
         case "performance" -> "performance";
         default -> "ui";
      };
      return new CanonicalCase(caseId, module, "覆盖 " + caseId, "已登录用户", "1. 执行步骤",
         "1. 已批准的可观察预期", "P0", "未执行", CanonicalCase.FORMAL, null,
         metadata(caseType, protocol, surface, target, testPointId, candidate, layer,
            "not_implemented", reason));
   }

   private static Map<String, Object> metadata(String caseType, String protocol, String surface,
                                               String target, String testPointId, String candidate,
                                               String layer, String automationStatus,
                                               String reason) {
      Map<String, Object> metadata = new LinkedHashMap<>();
      metadata.put("requirementCriteria", List.of("REQ-001/criterion-1"));
      metadata.put("testPointIds", List.of(testPointId));
      metadata.put("sourceCitations", List.of());
      metadata.put("sourceVersions", List.of("v1"));
      metadata.put("changeIds", List.of());
      metadata.put("priorityRationale", "fixture priority");
      metadata.put("protocol", protocol);
      metadata.put("surface", surface);
      metadata.put("target", target);
      metadata.put("fixtures", List.of("fixture data"));
      metadata.put("assertionPlan", List.of("observe the approved expected result"));
      metadata.put("oracle", "docs/prd.md#1");
      metadata.put("mockPolicy", "none");
      metadata.put("destructive", false);
      metadata.put("evidencePlan", List.of("authoring run evidence"));
      metadata.put("caseType", caseType);
      Map<String, Object> automation = new LinkedHashMap<>();
      automation.put("candidate", candidate);
      automation.put("layer", layer);
      automation.put("status", automationStatus);
      automation.put("reason", reason);
      automation.put("script_ref", "");
      automation.put("evidence_ref", "");
      metadata.put("automation", automation);
      return metadata;
   }

   /**
    * Copy of an approved case with {@code automation.candidate} implemented as the explicit
    * {@code yes} value. The returned value is not approved.
    */
   public static CanonicalCase withAutomationCandidate(CanonicalCase value, String candidate) {
      Map<String, Object> metadata = new LinkedHashMap<>(value.metadata());
      Map<String, Object> automation = new LinkedHashMap<>(value.metadataMap("automation"));
      automation.put("candidate", candidate);
      metadata.put("automation", automation);
      return new CanonicalCase(value.caseId(), value.module(), value.title(),
         value.preconditions(), value.steps(), value.expectedResult(), value.priority(),
         value.executionResult(), value.caseSet(), value.gap(), metadata);
   }

   /** Copy of a case whose automation projection omits {@code candidate} entirely. */
   public static CanonicalCase withoutAutomationCandidate(CanonicalCase value) {
      Map<String, Object> metadata = new LinkedHashMap<>(value.metadata());
      Map<String, Object> automation = new LinkedHashMap<>(value.metadataMap("automation"));
      automation.remove("candidate");
      metadata.put("automation", automation);
      return new CanonicalCase(value.caseId(), value.module(), value.title(),
         value.preconditions(), value.steps(), value.expectedResult(), value.priority(),
         value.executionResult(), value.caseSet(), value.gap(), metadata);
   }

   /**
    * Copy of an approved case with execution-only projections changed. The returned value is
    * deliberately not approved; it exists only to prove digests ignore projections.
    */
   public static CanonicalCase withExecutionProjection(CanonicalCase value, String executionResult,
                                                       String automationStatus, String scriptRef,
                                                       String evidenceRef) {
      Map<String, Object> metadata = new LinkedHashMap<>(value.metadata());
      Map<String, Object> automation = new LinkedHashMap<>(value.metadataMap("automation"));
      automation.put("status", automationStatus);
      automation.put("script_ref", scriptRef);
      automation.put("evidence_ref", evidenceRef);
      metadata.put("automation", automation);
      return new CanonicalCase(value.caseId(), value.module(), value.title(),
         value.preconditions(), value.steps(), value.expectedResult(), value.priority(),
         executionResult, value.caseSet(), value.gap(), metadata);
   }

   // ---- manifest and approval values ----

   public static AutomationManifest valid() {
      CanonicalCase testCase = formalApiCase();
      return new AutomationManifest(
         testCase.caseId(),
         AutomationManifest.caseDigest(testCase),
         "automation/features/USR-001.feature",
         List.of("USR-001-main", "USR-001-validation"),
         List.of("REQ-001/criterion-1"),
         List.of("USR-001-A1", "USR-001-A2"),
         SOURCE_SHA,
         AutomationManifest.VERIFIED,
         AutomationManifest.VERIFIED_GREEN,
         "runs/authoring/USR-001.json",
         List.of("run-authoring-1"),
         List.of(),
         AutomationManifest.RunProjection.empty());
   }

   /**
    * The same approved case/mapping after a bounded repair changed the exact final source bytes.
    * The source digest is different, so Task 5 mints a new confirmation key; the repair budget
    * itself belongs to Task 6 and is not reset here.
    */
   public static AutomationManifest validWithRepairedSource() {
      return valid().withSourceDigest("d".repeat(64));
   }

   public static ApprovalRecord casesApproval() {
      return new ApprovalRecord("approval-1", ApprovalRecord.KIND_CASES, "qa", "test",
         "2026-11-10T00:00:00Z", APPROVAL_SHA,
         new ArtifactRef("approvals/cases-approval-1.snapshot.json", APPROVAL_SHA, 100));
   }

   public static ApprovalRecord requirementsApproval() {
      return new ApprovalRecord("approval-r", ApprovalRecord.KIND_REQUIREMENTS, "qa", "test",
         "2026-11-10T00:00:00Z", APPROVAL_SHA,
         new ArtifactRef("approvals/requirements-approval-r.snapshot.json", APPROVAL_SHA, 100));
   }

   public static CaseApprovalRequest.ExecutionPolicy executionPolicy() {
      return new CaseApprovalRequest.ExecutionPolicy("staging", List.of("api.example.test"),
         List.of("rest"), List.of(), List.of("qa"), List.of("secret://qa/user"),
         List.of(), List.of(), "none", 0, 2);
   }

   // ---- deterministic fake channels ----

   public static AutomationChannel apiChannel() {
      return new FakeChannel("rest-api", Set.of("rest", "http", "https"), Set.of("api"), "");
   }

   public static AutomationChannel webChannel() {
      return new FakeChannel("web-browser", Set.of("web", "https", "http"),
         Set.of("web", "ui", "browser"), "");
   }

   /** A deliberately over-eager desktop-Web fake: it must still never be used for mobile. */
   public static AutomationChannel overEagerWebChannel() {
      return new FakeChannel("web-browser", Set.of(), Set.of(), "", true);
   }

   public static AutomationChannel nativeMobileChannel() {
      return new FakeChannel("native-mobile", Set.of("appium"), Set.of("mobile"), "");
   }

   public static AutomationChannel grpcChannelRequiringExtension() {
      return new FakeChannel("grpc-api", Set.of("grpc"), Set.of("grpc"), "grpc");
   }

   public static final class FakeChannel implements AutomationChannel {

      private final String id;
      private final Set<String> protocols;
      private final Set<String> surfaces;
      private final String requiredExtension;
      private final boolean supportsEverything;

      public FakeChannel(String id, Set<String> protocols, Set<String> surfaces,
                         String requiredExtension) {
         this(id, protocols, surfaces, requiredExtension, false);
      }

      public FakeChannel(String id, Set<String> protocols, Set<String> surfaces,
                         String requiredExtension, boolean supportsEverything) {
         this.id = id;
         this.protocols = new LinkedHashSet<>(protocols);
         this.surfaces = new LinkedHashSet<>(surfaces);
         this.requiredExtension = requiredExtension;
         this.supportsEverything = supportsEverything;
      }

      @Override
      public String id() {
         return id;
      }

      @Override
      public boolean supports(CanonicalCase testCase) {
         if (supportsEverything) {
            return true;
         }
         String caseType = testCase.metadataText("caseType").toLowerCase(Locale.ROOT);
         if ("performance".equals(caseType)) {
            return false;
         }
         if (isNativeMobile(testCase)) {
            return false;
         }
         String protocol = testCase.metadataText("protocol").toLowerCase(Locale.ROOT);
         String surface = testCase.metadataText("surface").toLowerCase(Locale.ROOT);
         return protocols.contains(protocol) && surfaces.contains(surface);
      }

      @Override
      public ChannelCapabilities capabilities(ChannelContext context) {
         boolean extensionAvailable = requiredExtension.isBlank()
            || context.extensionAvailable(requiredExtension);
         String protocol = protocols.isEmpty() ? id : protocols.iterator().next();
         return new ChannelCapabilities(id, protocol, List.copyOf(surfaces), requiredExtension,
            extensionAvailable, true, true, extensionAvailable, extensionAvailable, true,
            extensionAvailable);
      }

      @Override
      public AuthoringResult author(AuthoringContext context) {
         return new AuthoringResult(AutomationManifest.forCase(context.testCase()), List.of(),
            false, "yes");
      }

      private static boolean isNativeMobile(CanonicalCase testCase) {
         String surface = testCase.metadataText("surface").toLowerCase(Locale.ROOT);
         String protocol = testCase.metadataText("protocol").toLowerCase(Locale.ROOT);
         return Set.of("mobile", "native", "native-mobile", "appium", "ios", "android")
            .contains(surface)
            || Set.of("mobile", "appium").contains(protocol);
      }
   }

   public static List<String> mutable(List<String> values) {
      return new ArrayList<>(values);
   }
}
