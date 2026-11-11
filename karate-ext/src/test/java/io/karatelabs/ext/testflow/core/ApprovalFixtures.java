package io.karatelabs.ext.testflow.core;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.clarification.ClarificationFixtures;
import io.karatelabs.ext.testflow.clarification.ClarificationReport;
import io.karatelabs.ext.testflow.design.CaseAudit;
import io.karatelabs.ext.testflow.intake.EvidenceManifest;
import io.karatelabs.ext.testflow.intake.EvidenceReference;
import io.karatelabs.ext.testflow.intake.ImageFixtures;
import io.karatelabs.ext.testflow.intake.ImageInspectionLedger;
import io.karatelabs.ext.testflow.intake.SourceManifest;
import io.karatelabs.ext.testflow.requirements.RequirementDraftService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic workspace fixtures for the R approval tests.
 *
 * <p>The fixtures write real Task 2/4 definition artifacts and record a real Task 3 image-delivery
 * ledger entry, so the approval service is exercised against the same contracts the production
 * pipeline produces. No timestamp, random run id or execution projection is part of the R
 * definition digest.</p>
 */
public final class ApprovalFixtures {

   public static final String FLOW_ID = "flow-1";

   private static Path projectRoot;
   private static Workspace workspace;
   private static FlowStore store;
   private static ApprovalService approvals;

   private ApprovalFixtures() {
   }

   public static void install(Path root) {
      projectRoot = root.toAbsolutePath().normalize();
      workspace = Workspace.create(projectRoot, FLOW_ID);
      store = new FlowStore(workspace);
      store.create(TestFlowMode.REQUIREMENT_TO_AUTOMATION);
      TestFlowStateMachine machine = new TestFlowStateMachine();
      store.update(flow -> machine.transition(flow, TestFlowState.INTAKING));
      store.update(flow -> machine.transition(flow, TestFlowState.CLARIFYING));
      store.update(flow -> machine.transition(flow, TestFlowState.AWAITING_REQUIREMENTS_APPROVAL));
      writeValidDefinition();
      approvals = new ApprovalService(projectRoot);
   }

   public static ApprovalService approvals() {
      return approvals;
   }

   public static Workspace workspace() {
      return workspace;
   }

   public static Path projectRoot() {
      return projectRoot;
   }

   /**
    * Restores the accepted definition and returns an approval request that satisfies the R gate.
    * The accepted P1 risk and scope exclusion are the remaining items in the definition.
    */
   public static ApprovalRequest validR() {
      writeValidDefinition();
      return request();
   }

   /**
    * Writes the accepted definition with the supplied pre-R structured design evidence, then
    * returns an R request. RequirementDraftService copies the evidence into the immutable
    * requirements snapshot so the designer derives it from the approved R content.
    */
   public static ApprovalRequest validRWithDesignEvidence(Map<String, Object> designEvidence) {
      writeValidDefinition(designEvidence, true);
      return request();
   }

   /** Real R request whose optional Prompt scope is included in the R definition digest. */
   public static ApprovalRequest validRWithDesignEvidenceAndPromptScope(
      Map<String, Object> designEvidence, PromptRequirementScope promptScope) {
      writeValidDefinition(designEvidence, true);
      String digest = ApprovalDigest.requirements(workspace, promptScope).digest();
      return new ApprovalRequest("tester", "cli", digest, List.of("Q002"), List.of("N001"),
         "accepted remaining P1 risk and exclusion with Prompt scope", promptScope);
   }

   /** Approved definition without structured design evidence; design must fail closed. */
   public static ApprovalRequest validRWithoutDesignEvidence() {
      writeValidDefinition(null, false);
      return request();
   }

   private static ApprovalRequest request() {
      return new ApprovalRequest("tester", "cli", approvals.currentRequirementsDigest(FLOW_ID),
         List.of("Q002"), List.of("N001"), "accepted remaining P1 risk and exclusion");
   }

   /**
    * Writes an unresolved-P0 definition and returns a request for it. The open P0 must fail R
    * regardless of admission flags or a later confirmation of some other question.
    */
   public static ApprovalRequest withOpenP0() {
      writeDefinition(openP0Report());
      return new ApprovalRequest("tester", "cli", approvals.currentRequirementsDigest(FLOW_ID),
         List.of(), List.of(), "attempted approval with an open P0");
   }

   /**
    * Writes files that are execution projections or R-ineligible future design candidates. None
    * of them may change the definition digest or invalidate R.
    */
   public static void changeExecutionProjectionOnly() {
      writeJson("runs/execution-results.json", map(
         "schema", "karate-test-flow-execution/v1",
         "runId", "run-" + System.nanoTime(),
         "results", List.of()));
      writeJson("requirements/execution-projection.json", map("status", "green"));
      writeJson("requirements/lint-report.json", map(
         "approval", false,
         "readiness", "not_called_before_execution",
         "summary", map("errors", 0),
         "projection", "rewritten after approval"));
      writeJson("design/candidate-cases.json", map(
         "candidateCases", List.of(map("id", "TC-CAND-001", "gap", "future candidate"))));
      writeJson("design/canonical-cases.json", map(
         "formalCases", List.of(map("id", "TC-FORMAL-001"))));
   }

   /**
    * Changes definition text that R covers. This must change the digest and invalidate R.
    */
   public static void changeAcceptedRequirementText() {
      Path ledger = workspace.resolve("requirements/ledger.md");
      String text = readString(ledger);
      String changed = text.replace("主管可以删除任何待处理订单", "主管可以删除所有待处理订单");
      if (changed.equals(text)) {
         throw new IllegalStateException("fixture requirement text was not found in the ledger");
      }
      writeBytes(ledger, changed.getBytes(StandardCharsets.UTF_8));
   }

   public static ApprovalRequest requestWithAcceptances(List<String> riskIds,
                                                         List<String> exclusionIds) {
      return new ApprovalRequest("tester", "cli", approvals.currentRequirementsDigest(FLOW_ID),
         riskIds, exclusionIds, "");
   }

   /** Standard T execution authorization used by the case-approval tests. */
   public static CaseApprovalRequest.ExecutionPolicy validPolicy() {
      return new CaseApprovalRequest.ExecutionPolicy("staging",
         List.of("api.example.test"), List.of("https"), List.of(), List.of("tester"),
         List.of("env:TEST_TOKEN"), List.of(), List.of(), "no-external-mocks", 1, 2);
   }

   public static List<String> selectedFormalIds(Workspace target) {
      List<String> ids = new ArrayList<>();
      for (Map<String, Object> value : cases(target)) {
         if ("formal".equals(value.get("caseSet"))) {
            ids.add(String.valueOf(value.get("caseId")));
         }
      }
      return List.copyOf(ids);
   }

   public static List<String> candidateIds(Workspace target) {
      List<String> ids = new ArrayList<>();
      for (Map<String, Object> value : cases(target)) {
         if ("candidate".equals(value.get("caseSet"))) {
            ids.add(String.valueOf(value.get("caseId")));
         }
      }
      return List.copyOf(ids);
   }

   public static List<String> nonBlockingFindingIds(Workspace target) {
      Map<String, Object> audit = readObject(target.resolve("design/case-audit.json"));
      List<String> ids = new ArrayList<>();
      Object raw = audit.get("findings");
      if (raw instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?> map
               && CaseAudit.SEVERITY_NON_BLOCKING.equals(map.get("severity"))
               && map.get("findingId") instanceof String id) {
               ids.add(id);
            }
         }
      }
      return List.copyOf(ids);
   }

   /**
    * Builds a complete T request from the actual canonical candidates/gaps and audit findings, so
    * acceptance always names the actual set rather than an invented subset.
    */
   public static CaseApprovalRequest validT() {
      return validT(null);
   }

   /** Real T request including an optional Prompt-test scope in the T definition digest. */
   public static CaseApprovalRequest validT(PromptTestScope promptScope) {
      if (workspace == null || approvals == null) {
         throw new IllegalStateException("install the case-review fixture before validT()");
      }
      List<String> selected = selectedFormalIds(workspace);
      CaseApprovalRequest.ExecutionPolicy policy = validPolicy();
      String digest;
      try {
         digest = approvals.currentCasesDigest(FLOW_ID, selected, policy, promptScope);
      } catch (ApprovalRequiredException e) {
         throw new IllegalStateException("cannot compute the fixture T digest", e);
      }
      return new CaseApprovalRequest("tester", "cli", digest,
         nonBlockingFindingIds(workspace), candidateIds(workspace), selected, policy,
         "explicit T approval of the actual candidates, audit warnings and execution policy",
         promptScope);
   }

   private static List<Map<String, Object>> cases(Workspace target) {
      Map<String, Object> document = readObject(target.resolve("design/canonical-cases.json"));
      List<Map<String, Object>> cases = new ArrayList<>();
      Object raw = document.get("cases");
      if (raw instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?> map) {
               Map<String, Object> copy = new LinkedHashMap<>();
               map.forEach((key, value) -> copy.put(String.valueOf(key), value));
               cases.add(copy);
            }
         }
      }
      return cases;
   }

   private static Map<String, Object> readObject(Path path) {
      try {
         Object parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalStateException(path + " must contain a JSON object");
         }
         Map<String, Object> copy = new LinkedHashMap<>();
         map.forEach((key, value) -> copy.put(String.valueOf(key), value));
         return copy;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read fixture artifact: " + path, e);
      }
   }

   public static Map<String, Object> readJson(String relative) {
      try {
         Object parsed = Json.parseStrict(Files.readString(workspace.resolve(relative),
            StandardCharsets.UTF_8));
         @SuppressWarnings("unchecked")
         Map<String, Object> map = (Map<String, Object>) parsed;
         return map;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read fixture artifact: " + relative, e);
      }
   }

   public static void writeJson(String relative, Map<String, Object> value) {
      workspace.replaceAtomic(relative, jsonBytes(value));
   }

   public static void writeEvidenceManifest(EvidenceManifest manifest) {
      writeJson("source/evidence-manifest.json", manifest.toMap());
   }

   public static long approvalFileCount() {
      Path directory = workspace.resolve("approvals");
      if (!Files.isDirectory(directory)) {
         return 0;
      }
      try (var stream = Files.list(directory)) {
         return stream.filter(Files::isRegularFile).count();
      } catch (IOException e) {
         throw new UncheckedIOException("cannot list approvals", e);
      }
   }

   public static byte[] snapshotBytes(ApprovalRecord approval) {
      try {
         return Files.readAllBytes(workspace.resolve(approval.snapshot().path()));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read approval snapshot", e);
      }
   }

   private static void writeValidDefinition() {
      writeDefinition(validReport());
   }

   private static void writeValidDefinition(Map<String, Object> designEvidence, boolean include) {
      writeDefinition(validReport(), designEvidence, include);
   }

   private static void writeDefinition(Map<String, Object> reportValue) {
      writeDefinition(reportValue, null, true);
   }

   private static void writeDefinition(Map<String, Object> reportValue,
                                       Map<String, Object> designEvidence, boolean include) {
      @SuppressWarnings("unchecked")
      Map<String, Object> understanding =
         (Map<String, Object>) reportValue.get("requirement_understanding");
      if (include) {
         understanding.put("design_evidence", designEvidence == null
            ? ClarificationFixtures.designEvidence() : designEvidence);
      } else {
         understanding.remove("design_evidence");
      }
      byte[] documentBytes = String.join("\n",
         "# Prototype",
         "",
         "## Home",
         "",
         "The pending order list is visible to supervisors.",
         "",
         "主管可以删除任何待处理订单",
         "").getBytes(StandardCharsets.UTF_8);
      writeBytes(projectRoot.resolve("docs/prototype.md"), documentBytes);
      writeBytes(projectRoot.resolve("docs/images/home.png"), ImageFixtures.PNG);

      SourceManifest.SourceDocument document = new SourceManifest.SourceDocument(
         "docs/prototype.md", Sha256.a(documentBytes), documentBytes.length, "Prototype",
         List.of(new SourceManifest.Heading(1, "Prototype", 1),
            new SourceManifest.Heading(2, "Home", 3)),
         List.of(new SourceManifest.Section("SEC-001", "Prototype", 1, 1, 2),
            new SourceManifest.Section("SEC-002", "Home", 2, 3, 7)));
      SourceManifest sourceManifest = new SourceManifest(SourceManifest.SCHEMA, FLOW_ID,
         List.of(document), List.of());
      writeJson("source/source-manifest.json", sourceManifest.toMap());

      EvidenceReference pending = new EvidenceReference("EV-001",
         EvidenceReference.State.PENDING_INSPECTION, "docs/prototype.md", 6, "Home", "home",
         "images/home.png", "docs/images/home.png", false, "image/png",
         ImageFixtures.PNG_SHA256, (long) ImageFixtures.PNG.length, 2, 2, null);
      EvidenceManifest evidenceManifest = new EvidenceManifest(EvidenceManifest.SCHEMA, FLOW_ID,
         List.of(pending));
      writeJson("source/evidence-manifest.json", evidenceManifest.toMap());
      new ImageInspectionLedger(workspace).recordDelivered("EV-001", ImageFixtures.PNG_SHA256,
         "image/png", ImageFixtures.PNG.length, "fixture-run", 1);

      ClarificationReport report = ClarificationReport.from(reportValue);
      writeJson("clarification/clarification-report.json", report.value());
      writeBytes(workspace.resolve("clarification/clarification-report.md"),
         report.markdown().getBytes(StandardCharsets.UTF_8));
      new RequirementDraftService(workspace).write(report, sourceManifest);
   }

   private static Map<String, Object> validReport() {
      Map<String, Object> report = ClarificationFixtures.confirmedP0();
      @SuppressWarnings("unchecked")
      Map<String, Object> confirmed = (Map<String, Object>)
         ((List<?>) report.get("confirmed_items")).get(0);
      confirmed.put("source", "docs/prototype.md#L6");
      List<Map<String, Object>> questions = new ArrayList<>();
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> existing = (List<Map<String, Object>>) report.get("questions");
      questions.addAll(existing);
      questions.add(ClarificationFixtures.question("Q002", "展示",
         "空状态文案是什么？", "订单列表", "P1", "非阻断", "", "",
         ClarificationFixtures.resolution("open", "", "")));
      report.put("questions", questions);
      report.put("excluded_items", new ArrayList<>(List.of(
         ClarificationFixtures.excludedItem("N001", "导出功能本期不纳入", "后续版本", "Plan 03"))));
      report.put("admission", ClarificationFixtures.admission("有条件开测", true, false,
         "P1 风险待确认：空状态文案是什么？"));
      return report;
   }

   private static Map<String, Object> openP0Report() {
      Map<String, Object> report = ClarificationFixtures.openP0();
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> confirmed = (List<Map<String, Object>>) report
         .get("confirmed_items");
      confirmed.add(ClarificationFixtures.confirmedItem("C001", "主管可以删除任何待处理订单",
         "docs/prototype.md#L6", "订单管理", "P0 未回答"));
      return report;
   }

   private static Map<String, Object> map(Object... keyValues) {
      if (keyValues.length % 2 != 0) {
         throw new IllegalArgumentException("key/value pairs required");
      }
      Map<String, Object> map = new LinkedHashMap<>();
      for (int index = 0; index < keyValues.length; index += 2) {
         map.put(String.valueOf(keyValues[index]), keyValues[index + 1]);
      }
      return map;
   }

   private static byte[] jsonBytes(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static void writeBytes(Path path, byte[] bytes) {
      try {
         Files.createDirectories(path.getParent());
         Files.write(path, bytes);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot write fixture file: " + path, e);
      }
   }

   private static String readString(Path path) {
      try {
         return Files.readString(path, StandardCharsets.UTF_8);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read fixture file: " + path, e);
      }
   }
}
