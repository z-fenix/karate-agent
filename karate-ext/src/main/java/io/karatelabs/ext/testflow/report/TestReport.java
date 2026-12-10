package io.karatelabs.ext.testflow.report;

import io.karatelabs.ext.testflow.bug.BugDraft;
import io.karatelabs.ext.testflow.design.TraceLink;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable execution report over every approved selected case.
 *
 * <p>{@code testVerdict} is {@code PASS} only when every approved case is a real business pass,
 * no case is blocked/unimplemented/pending/not-run and all digest/link/CRC checks pass. Product
 * failures yield {@code FAIL}; any incomplete accounting or integrity failure yields
 * {@code INCOMPLETE}, never a success summary. All spec §13 sections are always present.</p>
 */
public record TestReport(
   String schema,
   String flowId,
   String testVerdict,
   int uniqueApprovedCaseCount,
   int executedUniqueCaseCount,
   int passedCount,
   int failedCount,
   int pendingCount,
   int notRunCount,
   int blockedCount,
   int unimplementedCount,
   int scenarioCount,
   int stepCount,
   int assertionCount,
   int runCount,
   int mockModelOracleOnlyCount,
   List<CaseReport> cases,
   List<BugDraft> bugs,
   List<ReportRequest.BugRejection> notCreatedBugs,
   Map<String, Object> sections,
   List<String> integrityIssues,
   List<String> disclosures
) {

   public static final String SCHEMA = "karate-test-flow-execution-report/v1";
   public static final String PASS = "PASS";
   public static final String FAIL = "FAIL";
   public static final String INCOMPLETE = "INCOMPLETE";

   public static final List<String> SECTION_KEYS = List.of(
      "1-inputs", "2-admission", "3-distribution", "4-results", "5-layers", "6-traceability",
      "7-coverage", "8-environment", "9-failures-repairs", "10-auxiliary", "11-bugs");

   public static final List<String> SECTION_TITLES = List.of(
      "输入文档/图片 hash 和审批版本",
      "准入结论、已接受风险、范围排除和候选 gap",
      "正式用例唯一总数、用例分布、主套件分布、自动化适用/实现/verified 分布",
      "实际选择、通过、不通过、待定、未执行数、原始 scenario/run 数和实际结果",
      "authoring/dry-run/formal 的明确区分",
      "每个 case → script → scenario → formal run → failure/Bug 的链接",
      "Requirement matrix/gaps/readiness、API/rule coverage 和 evidence qualifiers",
      "环境、target/provider、配置、浏览器和协议能力限制",
      "失败分类、修复尝试和最终保存源 hash",
      "条件回归范围、未选理由和辅助分析输入/规则命中/证据缺口/reviewStatus",
      "Bug 草稿列表和未生成 Bug 的失败原因");

   public TestReport {
      schema = Objects.requireNonNull(schema, "schema");
      if (!SCHEMA.equals(schema)) {
         throw new IllegalArgumentException("report schema must be " + SCHEMA);
      }
      flowId = Objects.requireNonNull(flowId, "flowId");
      testVerdict = Objects.requireNonNull(testVerdict, "testVerdict");
      cases = List.copyOf(Objects.requireNonNull(cases, "cases"));
      bugs = List.copyOf(Objects.requireNonNull(bugs, "bugs"));
      notCreatedBugs = List.copyOf(Objects.requireNonNull(notCreatedBugs, "notCreatedBugs"));
      sections = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(
         Objects.requireNonNull(sections, "sections")));
      integrityIssues = List.copyOf(Objects.requireNonNull(integrityIssues, "integrityIssues"));
      disclosures = List.copyOf(Objects.requireNonNull(disclosures, "disclosures"));
   }

   public int totalCount() {
      return passedCount + failedCount + pendingCount + notRunCount;
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("schema", schema);
      value.put("flowId", flowId);
      value.put("testVerdict", testVerdict);
      Map<String, Object> counts = new LinkedHashMap<>();
      counts.put("uniqueApprovedCases", uniqueApprovedCaseCount);
      counts.put("executedUniqueCases", executedUniqueCaseCount);
      counts.put("passed", passedCount);
      counts.put("failed", failedCount);
      counts.put("pending", pendingCount);
      counts.put("notRun", notRunCount);
      counts.put("blocked", blockedCount);
      counts.put("unimplemented", unimplementedCount);
      counts.put("scenarios", scenarioCount);
      counts.put("steps", stepCount);
      counts.put("assertions", assertionCount);
      counts.put("runs", runCount);
      counts.put("mockModelOracleOnly", mockModelOracleOnlyCount);
      value.put("counts", counts);
      List<Map<String, Object>> caseValues = new ArrayList<>();
      for (CaseReport report : cases) {
         caseValues.add(report.toMap());
      }
      value.put("cases", caseValues);
      List<Map<String, Object>> bugValues = new ArrayList<>();
      for (BugDraft bug : bugs) {
         bugValues.add(bug.toMap());
      }
      value.put("bugs", bugValues);
      List<Map<String, Object>> rejectionValues = new ArrayList<>();
      for (ReportRequest.BugRejection rejection : notCreatedBugs) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("caseId", rejection.caseId());
         row.put("runId", rejection.runId());
         row.put("classification", rejection.classification());
         row.put("reason", rejection.reason());
         rejectionValues.add(row);
      }
      value.put("notCreatedBugs", rejectionValues);
      value.put("sections", sections);
      value.put("integrityIssues", integrityIssues);
      value.put("disclosures", disclosures);
      return value;
   }

   public String markdown() {
      StringBuilder out = new StringBuilder();
      out.append("# 测试执行报告 — ").append(flowId).append("\n\n");
      out.append("- testVerdict=").append(testVerdict).append('\n');
      out.append("- 唯一已批准用例=").append(uniqueApprovedCaseCount).append('\n');
      out.append("- 通过/不通过/待定/未执行=").append(passedCount).append('/')
         .append(failedCount).append('/').append(pendingCount).append('/')
         .append(notRunCount).append('\n');
      out.append("- 阻塞/未实现=").append(blockedCount).append('/')
         .append(unimplementedCount).append('\n');
      out.append("- scenario/step/assertion/run=").append(scenarioCount).append('/')
         .append(stepCount).append('/').append(assertionCount).append('/')
         .append(runCount).append("\n\n");
      int index = 0;
      for (String key : SECTION_KEYS) {
         out.append("## ").append(index + 1).append(". ")
            .append(SECTION_TITLES.get(index)).append("\n\n");
         render(out, sections.get(key), "");
         out.append('\n');
         index++;
      }
      return out.toString();
   }

   private static void render(StringBuilder out, Object value, String indent) {
      if (value instanceof Map<?, ?> map) {
         for (Map.Entry<?, ?> entry : map.entrySet()) {
            Object item = entry.getValue();
            if (item instanceof Map<?, ?> || item instanceof List<?>) {
               out.append(indent).append("- **").append(entry.getKey()).append("**:\n");
               render(out, item, indent + "  ");
            } else {
               out.append(indent).append("- **").append(entry.getKey()).append("**: ")
                  .append(item == null ? "" : item).append('\n');
            }
         }
         return;
      }
      if (value instanceof List<?> list) {
         if (list.isEmpty()) {
            out.append(indent).append("- 无\n");
            return;
         }
         for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
               StringBuilder row = new StringBuilder();
               for (Map.Entry<?, ?> entry : map.entrySet()) {
                  if (row.length() > 0) {
                     row.append("；");
                  }
                  row.append(entry.getKey()).append('=').append(entry.getValue());
               }
               out.append(indent).append("- ").append(row).append('\n');
            } else {
               out.append(indent).append("- ").append(item).append('\n');
            }
         }
         return;
      }
      out.append(indent).append(value == null ? "无" : value).append('\n');
   }

   /** One approved case's report projection; case, run and evidence identity stay explicit. */
   public record CaseReport(
      String caseId,
      String title,
      String module,
      String priority,
      String executionResult,
      String rawStatus,
      String runType,
      String runId,
      String evidenceQualifier,
      String failureClassification,
      boolean diagnosisRequired,
      String sourceDigest,
      String scriptRef,
      List<String> scenarioIds,
      List<String> assertionIds,
      boolean blocked,
      boolean unimplemented,
      boolean mockModelOracleTechnicalGreen,
      String bugId,
      List<String> evidenceRefs,
      List<String> disclosures,
      List<String> issues,
      String automationStatus,
      String technicalValidation,
      List<TraceLink> designTraceability
   ) {

      public CaseReport(String caseId, String title, String module, String priority,
                        String executionResult, String rawStatus, String runType, String runId,
                        String evidenceQualifier, String failureClassification, boolean diagnosisRequired,
                        String sourceDigest, String scriptRef, List<String> scenarioIds, List<String> assertionIds,
                        boolean blocked, boolean unimplemented, boolean mockModelOracleTechnicalGreen,
                        String bugId, List<String> evidenceRefs, List<String> disclosures, List<String> issues,
                        String automationStatus, String technicalValidation) {
         this(caseId, title, module, priority, executionResult, rawStatus, runType, runId,
            evidenceQualifier, failureClassification, diagnosisRequired, sourceDigest, scriptRef,
            scenarioIds, assertionIds, blocked, unimplemented, mockModelOracleTechnicalGreen,
            bugId, evidenceRefs, disclosures, issues, automationStatus, technicalValidation, List.of());
      }

      public CaseReport(String caseId, String title, String module, String priority,
                        String executionResult, String rawStatus, String runType, String runId,
                        String evidenceQualifier, String failureClassification, boolean diagnosisRequired,
                        String sourceDigest, String scriptRef, List<String> scenarioIds, List<String> assertionIds,
                        boolean blocked, boolean unimplemented, boolean mockModelOracleTechnicalGreen,
                        String bugId, List<String> evidenceRefs, List<String> disclosures, List<String> issues) {
         this(caseId, title, module, priority, executionResult, rawStatus, runType, runId,
            evidenceQualifier, failureClassification, diagnosisRequired, sourceDigest, scriptRef,
            scenarioIds, assertionIds, blocked, unimplemented, mockModelOracleTechnicalGreen,
            bugId, evidenceRefs, disclosures, issues, "", "");
      }

      public CaseReport {
         caseId = Objects.requireNonNull(caseId, "caseId");
         title = text(title);
         module = text(module);
         priority = text(priority);
         executionResult = Objects.requireNonNull(executionResult, "executionResult");
         rawStatus = text(rawStatus);
         runType = text(runType);
         runId = text(runId);
         evidenceQualifier = text(evidenceQualifier);
         failureClassification = text(failureClassification);
         sourceDigest = text(sourceDigest);
         scriptRef = text(scriptRef);
         scenarioIds = List.copyOf(scenarioIds == null ? List.of() : scenarioIds);
         assertionIds = List.copyOf(assertionIds == null ? List.of() : assertionIds);
         bugId = text(bugId);
         evidenceRefs = List.copyOf(evidenceRefs == null ? List.of() : evidenceRefs);
         disclosures = List.copyOf(disclosures == null ? List.of() : disclosures);
         automationStatus = text(automationStatus);
         technicalValidation = text(technicalValidation);
         designTraceability = List.copyOf(designTraceability == null ? List.of() : designTraceability);
         issues = List.copyOf(issues == null ? List.of() : issues);
      }

      List<Map<String, Object>> traceRows() {
         return designTraceability.stream().map(TraceLink::toMap).toList();
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("caseId", caseId);
         value.put("title", title);
         value.put("module", module);
         value.put("priority", priority);
         value.put("automationStatus", automationStatus);
         value.put("technicalValidation", technicalValidation);
         value.put("executionResult", executionResult);
         value.put("rawStatus", rawStatus);
         value.put("runType", runType);
         value.put("runId", runId);
         value.put("evidenceQualifier", evidenceQualifier);
         value.put("failureClassification", failureClassification);
         value.put("diagnosisRequired", diagnosisRequired);
         value.put("sourceDigest", sourceDigest);
         value.put("scriptRef", scriptRef);
         value.put("scenarioIds", scenarioIds);
         value.put("assertionIds", assertionIds);
         value.put("designTraceability", traceRows());
         value.put("blocked", blocked);
         value.put("unimplemented", unimplemented);
         value.put("mockModelOracleTechnicalGreen", mockModelOracleTechnicalGreen);
         value.put("bugId", bugId);
         value.put("evidenceRefs", evidenceRefs);
         value.put("disclosures", disclosures);
         value.put("issues", issues);
         return value;
      }
   }

   private static String text(String value) {
      return value == null ? "" : value;
   }
}
