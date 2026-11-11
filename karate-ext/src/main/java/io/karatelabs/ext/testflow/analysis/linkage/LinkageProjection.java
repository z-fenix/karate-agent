package io.karatelabs.ext.testflow.analysis.linkage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The typed linkage index persisted beside a linkage analysis envelope (§9.10.6).
 *
 * <p>The index is a fixed-order <b>index</b>, not a replacement for child reports: each mandatory
 * child is referenced by its exact analysis id, report digest and JSON/Markdown paths, and the
 * child report stays independently readable. The index only adds derived evidence references,
 * module/risk consistency findings and the completion status. It never upgrades a child's origin,
 * never skips a child gate, never produces an aggregate business verdict and never uses the
 * optional Prompt branch to make an incomplete linkage complete.</p>
 */
public record LinkageProjection(
   String schema,
   List<String> childWorkflowOrder,
   List<ChildReport> childReports,
   PromptBranch optionalPrompt,
   List<String> evidenceRefs,
   List<ConsistencyFinding> consistencyFindings,
   String linkageStatus,
   List<String> missingChildren,
   String regressionAnalysisId,
   String regressionDigest,
   String releaseDecision,
   String executionResult
) {

   public static final String SCHEMA = "karate-test-flow-analysis-linkage/v1";

   public static final String STATUS_COMPLETE = "complete";
   public static final String STATUS_INCOMPLETE = "incomplete";

   public static final String CHILD_COMPLETE = "COMPLETE";
   public static final String CHILD_INCOMPLETE = "INCOMPLETE";
   public static final String CHILD_BLOCKED = "BLOCKED";
   public static final String CHILD_FAILED = "FAILED";

   public static final List<String> STATUSES = List.of(STATUS_COMPLETE, STATUS_INCOMPLETE);
   public static final List<String> CHILD_STATUSES = List.of(
      CHILD_COMPLETE, CHILD_INCOMPLETE, CHILD_BLOCKED, CHILD_FAILED);
   public static final List<String> ORDER = List.of("bug", "log", "sql", "regression");
   public static final String PROMPT_PURPOSE = "bug-analysis-prompt";

   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
   private static final List<String> RISK_ORDER = List.of("P0", "P1", "P2", "P3");

   public LinkageProjection {
      Objects.requireNonNull(schema, "schema");
      childWorkflowOrder = childWorkflowOrder == null
         ? List.of() : List.copyOf(childWorkflowOrder);
      childReports = childReports == null ? List.of() : List.copyOf(childReports);
      evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
      consistencyFindings = consistencyFindings == null
         ? List.of() : List.copyOf(consistencyFindings);
      missingChildren = missingChildren == null ? List.of() : List.copyOf(missingChildren);
   }

   public Map<String, Object> toMap() {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("schema", schema);
      map.put("childWorkflowOrder", childWorkflowOrder);
      List<Map<String, Object>> children = new ArrayList<>();
      for (ChildReport child : childReports) {
         children.add(child.toMap());
      }
      map.put("childReports", children);
      map.put("optionalPrompt", optionalPrompt == null ? null : optionalPrompt.toMap());
      map.put("evidenceRefs", evidenceRefs);
      List<Map<String, Object>> findings = new ArrayList<>();
      for (ConsistencyFinding finding : consistencyFindings) {
         findings.add(finding.toMap());
      }
      map.put("consistencyFindings", findings);
      map.put("linkageStatus", linkageStatus);
      map.put("missingChildren", missingChildren);
      map.put("regressionAnalysisId", regressionAnalysisId);
      map.put("regressionDigest", regressionDigest);
      map.put("releaseDecision", releaseDecision);
      map.put("executionResult", executionResult);
      return map;
   }

   public static LinkageProjection fromMap(Map<String, Object> value) {
      if (value == null) {
         return null;
      }
      List<ChildReport> children = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("childReports"))) {
         children.add(ChildReport.fromMap(row));
      }
      List<ConsistencyFinding> findings = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("consistencyFindings"))) {
         findings.add(ConsistencyFinding.fromMap(row));
      }
      Map<String, Object> prompt = map(value.get("optionalPrompt"));
      return new LinkageProjection(string(value.get("schema")),
         strings(value.get("childWorkflowOrder")), children,
         prompt == null ? null : PromptBranch.fromMap(prompt),
         strings(value.get("evidenceRefs")), findings, string(value.get("linkageStatus")),
         strings(value.get("missingChildren")), string(value.get("regressionAnalysisId")),
         string(value.get("regressionDigest")), string(value.get("releaseDecision")),
         string(value.get("executionResult")));
   }

   /**
    * Deterministic contract violations. Correctly composed linkage output has none; a projection
    * that replaces child reports with one aggregate narrative, copies evidence, skips a child gate
    * or fabricates a complete/release/execution claim does.
    */
   public List<String> contractViolations() {
      List<String> violations = new ArrayList<>();
      if (!SCHEMA.equals(schema)) {
         violations.add("linkage.schema: expected " + SCHEMA);
      }
      if (!ORDER.equals(childWorkflowOrder)) {
         violations.add("linkage.order.invalid: expected " + ORDER + " but was "
            + childWorkflowOrder);
      }
      if (childReports.size() != ORDER.size()) {
         violations.add("linkage.child.count: expected four independent child reports but was "
            + childReports.size());
      }
      Set<String> workflows = new LinkedHashSet<>();
      for (int i = 0; i < childReports.size(); i++) {
         ChildReport child = childReports.get(i);
         if (child == null) {
            violations.add("linkage.child.missing:" + i);
            continue;
         }
         if (i < ORDER.size() && !ORDER.get(i).equals(child.workflow())) {
            violations.add("linkage.child.order: position " + i + " must be " + ORDER.get(i)
               + " but was " + child.workflow());
         }
         if (!workflows.add(child.workflow())) {
            violations.add("linkage.child.duplicate:" + child.workflow());
         }
         if (!CHILD_STATUSES.contains(child.status())) {
            violations.add("linkage.child.status.invalid:" + child.workflow() + ":"
               + child.status());
         }
         if (!child.derivedReference()) {
            violations.add("linkage.child.reference.not-derived:" + child.workflow());
         }
         boolean hasReport = CHILD_COMPLETE.equals(child.status())
            || CHILD_INCOMPLETE.equals(child.status());
         if (hasReport) {
            if (blank(child.analysisId()) || blank(child.reportDigest())
               || blank(child.jsonPath()) || blank(child.markdownPath())
               || !DIGEST.matcher(child.reportDigest()).matches()) {
               violations.add("linkage.child.reference.missing:" + child.workflow());
            }
         } else if (!blank(child.analysisId()) || !blank(child.reportDigest())
            || !blank(child.jsonPath()) || !blank(child.markdownPath())) {
            violations.add("linkage.child.reference.unexpected:" + child.workflow());
         }
      }
      if (!STATUSES.contains(linkageStatus)) {
         violations.add("linkage.status.invalid:" + linkageStatus);
      } else {
         boolean allComplete = childReports.size() == ORDER.size()
            && childReports.stream().allMatch(child -> child != null
               && CHILD_COMPLETE.equals(child.status()))
            && missingChildren.isEmpty();
         if (STATUS_COMPLETE.equals(linkageStatus) && !allComplete) {
            violations.add("linkage.status.mismatch: complete linkage requires four complete "
               + "child reports");
         }
         if (STATUS_INCOMPLETE.equals(linkageStatus) && allComplete) {
            violations.add("linkage.status.mismatch: fully complete child reports must not be "
               + "reported as incomplete");
         }
      }
      Set<String> nonComplete = new LinkedHashSet<>();
      for (ChildReport child : childReports) {
         if (child != null && !CHILD_COMPLETE.equals(child.status())) {
            nonComplete.add(child.workflow());
         }
      }
      Set<String> declaredMissing = new LinkedHashSet<>(missingChildren);
      if (!nonComplete.equals(declaredMissing)) {
         violations.add("linkage.missingChildren.mismatch: expected " + nonComplete
            + " but was " + declaredMissing);
      }
      List<String> observedRisks = riskLevels();
      boolean divergent = observedRisks.size() > 1;
      boolean reportedDivergence = consistencyFindings.stream()
         .anyMatch(finding -> "risk.divergent".equals(finding.code()));
      if (divergent && !reportedDivergence) {
         violations.add("linkage.risk.divergence-unreported: child risk levels "
            + observedRisks + " differ and must not be flattened to a uniform P0");
      }
      if (!divergent && reportedDivergence) {
         violations.add("linkage.risk.divergence-fabricated: the child reports do not diverge");
      }
      for (String module : sharedModules()) {
         boolean reported = consistencyFindings.stream()
            .anyMatch(finding -> "module.shared".equals(finding.code())
               && finding.modules().contains(module));
         if (!reported) {
            violations.add("linkage.module.shared-unreported:" + module);
         }
      }
      ChildReport regressionChild = null;
      for (ChildReport child : childReports) {
         if (child != null && "regression".equals(child.workflow())) {
            regressionChild = child;
            break;
         }
      }
      boolean regressionReport = regressionChild != null
         && (CHILD_COMPLETE.equals(regressionChild.status())
            || CHILD_INCOMPLETE.equals(regressionChild.status()));
      if (regressionReport && (blank(regressionAnalysisId) || blank(regressionDigest)
         || !DIGEST.matcher(regressionDigest).matches())) {
         violations.add("linkage.regression.reference.missing");
      }
      if (regressionReport && !blank(regressionAnalysisId) && !blank(regressionDigest)
         && (!regressionAnalysisId.equals(regressionChild.analysisId())
            || !regressionDigest.equals(regressionChild.reportDigest()))) {
         violations.add("linkage.regression.reference.mismatch: the regression identity must "
            + "match the independently readable regression child report");
      }
      if (!regressionReport && (!blank(regressionAnalysisId) || !blank(regressionDigest))) {
         violations.add("linkage.regression.reference.unexpected");
      }
      if (optionalPrompt != null) {
         if (optionalPrompt.mandatory()) {
            violations.add("linkage.prompt.mandatory");
         }
         if (!PROMPT_PURPOSE.equals(optionalPrompt.purpose())) {
            violations.add("linkage.prompt.purpose");
         }
         boolean promptReport = List.of("COMPLETE", "INCOMPLETE", "NOT_RUN")
            .contains(optionalPrompt.status());
         if (promptReport && (blank(optionalPrompt.analysisId())
            || blank(optionalPrompt.reportDigest())
            || !DIGEST.matcher(optionalPrompt.reportDigest()).matches())) {
            violations.add("linkage.prompt.reference.missing");
         }
      }
      if (releaseDecision != null) {
         violations.add("linkage.release.decision");
      }
      if (executionResult != null) {
         violations.add("linkage.execution.prefilled");
      }
      return List.copyOf(violations);
   }

   /** Distinct child risk levels in deterministic severity order (P0 first). */
   public List<String> riskLevels() {
      Set<String> observed = new LinkedHashSet<>();
      for (ChildReport child : childReports) {
         if (child != null && child.riskLevel() != null
            && RISK_ORDER.contains(child.riskLevel())) {
            observed.add(child.riskLevel());
         }
      }
      List<String> ordered = new ArrayList<>(RISK_ORDER);
      ordered.retainAll(observed);
      return List.copyOf(ordered);
   }

   /** Modules explicitly named by more than one mandatory child report. */
   public List<String> sharedModules() {
      Map<String, Set<String>> workflows = new LinkedHashMap<>();
      for (ChildReport child : childReports) {
         if (child == null) {
            continue;
         }
         for (String module : child.modules()) {
            workflows.computeIfAbsent(module, key -> new LinkedHashSet<>())
               .add(child.workflow());
         }
      }
      List<String> shared = new ArrayList<>();
      for (Map.Entry<String, Set<String>> entry : workflows.entrySet()) {
         if (entry.getValue().size() > 1) {
            shared.add(entry.getKey());
         }
      }
      return List.copyOf(shared);
   }

   /**
    * The index Markdown. It references child reports and records consistency findings; it does not
    * render an aggregate diagnosis or a release/business conclusion.
    */
   public String markdown() {
      StringBuilder out = new StringBuilder();
      out.append("## 联动索引\n\n");
      out.append("> 本文件只是固定顺序索引，不替代任何子报告。每个子工作流保留自己的输入门槛、")
         .append("证据来源和独立报告；上游报告仅作派生引用，不升级证据、不跳过下游门禁。\n\n");
      out.append("| 顺序 | 子工作流 | 状态 | analysisId | reportDigest |\n")
         .append("|---|---|---|---|---|\n");
      int index = 1;
      for (ChildReport child : childReports) {
         out.append('|').append(index++).append('|').append(cell(child.workflow()))
            .append('|').append(cell(child.status()))
            .append('|').append(cell(child.analysisId()))
            .append('|').append(cell(child.reportDigest())).append("|\n");
      }
      out.append("\n");
      out.append("### 子报告引用\n\n");
      for (ChildReport child : childReports) {
         out.append("- ").append(cell(child.workflow())).append(": status=")
            .append(cell(child.status())).append(", analysisId=")
            .append(cell(child.analysisId())).append(", reportDigest=")
            .append(cell(child.reportDigest())).append(", jsonPath=")
            .append(cell(child.jsonPath())).append(", markdownPath=")
            .append(cell(child.markdownPath())).append(", derivedReference=")
            .append(child.derivedReference()).append('\n');
      }
      out.append("\n### 模块/风险一致性\n\n");
      if (consistencyFindings.isEmpty()) {
         out.append("无额外一致性观察。\n");
      } else {
         out.append("| code | detail | modules | riskLevels |\n|---|---|---|---|\n");
         for (ConsistencyFinding finding : consistencyFindings) {
            out.append('|').append(cell(finding.code()))
               .append('|').append(cell(finding.detail()))
               .append('|').append(cell(String.join(", ", finding.modules())))
               .append('|').append(cell(String.join(", ", finding.riskLevels())))
               .append("|\n");
         }
      }
      out.append("\n### 可选 Prompt 第五路\n\n");
      if (optionalPrompt == null) {
         out.append("未提供。Prompt 不是必选分支。\n");
      } else {
         out.append("- purpose: ").append(cell(optionalPrompt.purpose())).append('\n');
         out.append("- mandatory: false\n");
         out.append("- status: ").append(cell(optionalPrompt.status())).append('\n');
         out.append("- analysisId: ").append(cell(optionalPrompt.analysisId())).append('\n');
         out.append("- 只用于检查 Bug-analysis prompt，不能改变业务用例结果或创建产品 Bug。\n");
      }
      out.append("\n### 完成状态\n\n");
      out.append("linkageStatus=").append(cell(linkageStatus)).append('\n');
      if (!missingChildren.isEmpty()) {
         out.append("缺失的强制子工作流：")
            .append(cell(String.join(", ", missingChildren))).append('\n');
      }
      out.append("缺失任一强制子输入或报告时为 incomplete，不能声称完整诊断。\n");
      out.append("本索引不产生发布决定或业务测试判定；任何新回归范围必须返回 Audit/T。\n");
      out.append("\n## 人工复核清单\n\n");
      out.append("- [ ] 确认四份子报告均按固定顺序独立可读，索引未替代子报告\n");
      out.append("- [ ] 确认模块/风险一致性观察保留各子报告原值，未统一为 P0\n");
      out.append("- [ ] 确认缺失或未完成的子工作流已如实记录，未声称完整诊断\n");
      out.append("- [ ] 确认可选 Prompt 第五路非必选，未改变业务结果或创建产品 Bug\n");
      out.append("- [ ] 确认任何新回归范围返回 Audit/T，未直接执行或重跑\n");
      return out.toString();
   }

   /** One independently readable mandatory child report reference. */
   public record ChildReport(
      String workflow,
      String status,
      String childFlowId,
      String analysisId,
      String reportDigest,
      String jsonPath,
      String markdownPath,
      boolean derivedReference,
      String evidenceRef,
      String riskLevel,
      List<String> modules,
      List<String> blockers,
      String detail
   ) {
      public ChildReport {
         Objects.requireNonNull(workflow, "workflow");
         Objects.requireNonNull(status, "status");
         modules = modules == null ? List.of() : List.copyOf(modules);
         blockers = blockers == null ? List.of() : List.copyOf(blockers);
      }

      public Map<String, Object> toMap() {
         Map<String, Object> map = new LinkedHashMap<>();
         map.put("workflow", workflow);
         map.put("status", status);
         map.put("childFlowId", childFlowId);
         map.put("analysisId", analysisId);
         map.put("reportDigest", reportDigest);
         map.put("jsonPath", jsonPath);
         map.put("markdownPath", markdownPath);
         map.put("derivedReference", derivedReference);
         map.put("evidenceRef", evidenceRef);
         map.put("riskLevel", riskLevel);
         map.put("modules", modules);
         map.put("blockers", blockers);
         map.put("detail", detail);
         return map;
      }

      public static ChildReport fromMap(Map<String, Object> value) {
         return new ChildReport(string(value.get("workflow")), string(value.get("status")),
            string(value.get("childFlowId")), string(value.get("analysisId")),
            string(value.get("reportDigest")), string(value.get("jsonPath")),
            string(value.get("markdownPath")),
            Boolean.TRUE.equals(value.get("derivedReference")),
            string(value.get("evidenceRef")), string(value.get("riskLevel")),
            strings(value.get("modules")), strings(value.get("blockers")),
            string(value.get("detail")));
      }
   }

   /** The optional fifth Prompt branch, always non-mandatory and scoped to the Bug prompt. */
   public record PromptBranch(
      String analysisId,
      String reportDigest,
      String status,
      boolean mandatory,
      String purpose,
      String detail
   ) {
      public Map<String, Object> toMap() {
         Map<String, Object> map = new LinkedHashMap<>();
         map.put("analysisId", analysisId);
         map.put("reportDigest", reportDigest);
         map.put("status", status);
         map.put("mandatory", mandatory);
         map.put("purpose", purpose);
         map.put("detail", detail);
         return map;
      }

      public static PromptBranch fromMap(Map<String, Object> value) {
         return new PromptBranch(string(value.get("analysisId")),
            string(value.get("reportDigest")), string(value.get("status")),
            Boolean.TRUE.equals(value.get("mandatory")), string(value.get("purpose")),
            string(value.get("detail")));
      }
   }

   /** One deterministic module/risk consistency observation derived from child reports. */
   public record ConsistencyFinding(
      String code,
      String detail,
      List<String> modules,
      List<String> riskLevels,
      List<String> evidenceRefs
   ) {
      public ConsistencyFinding {
         Objects.requireNonNull(code, "code");
         Objects.requireNonNull(detail, "detail");
         modules = modules == null ? List.of() : List.copyOf(modules);
         riskLevels = riskLevels == null ? List.of() : List.copyOf(riskLevels);
         evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
      }

      public Map<String, Object> toMap() {
         Map<String, Object> map = new LinkedHashMap<>();
         map.put("code", code);
         map.put("detail", detail);
         map.put("modules", modules);
         map.put("riskLevels", riskLevels);
         map.put("evidenceRefs", evidenceRefs);
         return map;
      }

      public static ConsistencyFinding fromMap(Map<String, Object> value) {
         return new ConsistencyFinding(string(value.get("code")), string(value.get("detail")),
            strings(value.get("modules")), strings(value.get("riskLevels")),
            strings(value.get("evidenceRefs")));
      }
   }

   private static String cell(Object value) {
      if (value == null) {
         return "";
      }
      return String.valueOf(value)
         .replace("&", "&amp;")
         .replace("<", "&lt;")
         .replace(">", "&gt;")
         .replace("\r", " ")
         .replace("\n", " ")
         .replace("|", "\\|");
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static List<String> strings(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<String> values = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof String text && !text.isBlank()) {
            values.add(text);
         }
      }
      return values;
   }

   private static Map<String, Object> map(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return null;
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }

   private static List<Map<String, Object>> maps(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<Map<String, Object>> values = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put(String.valueOf(key), item));
            values.add(copy);
         }
      }
      return values;
   }
}
