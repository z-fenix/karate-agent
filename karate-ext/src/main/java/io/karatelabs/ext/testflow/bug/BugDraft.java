package io.karatelabs.ext.testflow.bug;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Local, redacted product Bug draft.
 *
 * <p>The draft is deliberately not a tracker issue: {@code status=draft}, severity and priority
 * stay {@code UNTRIAGED}, owner and external tracker key stay unset, and only local JSON plus
 * Markdown are produced. The ten-section toolbox view is auxiliary analysis; hypotheses and
 * historical links there never become expected/actual/root-cause facts.</p>
 */
public record BugDraft(
   String schema,
   String bugId,
   String fingerprint,
   String status,
   String classification,
   String title,
   String summary,
   List<String> requirementCriteria,
   String caseId,
   String casePriority,
   String scriptRef,
   String scenarioStableId,
   String failedStep,
   String assertionId,
   String runId,
   String runType,
   String sourceDigest,
   String approvedCaseDigest,
   String firstSeen,
   String lastSeen,
   List<String> regressionHistory,
   String environment,
   String target,
   String provider,
   String protocol,
   String browser,
   String mockDisclosure,
   String preconditions,
   List<String> approvedReproductionSteps,
   String automationReference,
   String expected,
   String actual,
   String failureMessage,
   List<BugEvidence.Evidence> evidence,
   List<String> suppressionDisclosures,
   String severity,
   String priority,
   String owner,
   String externalTrackerKey,
   BugEvidence.AuxiliaryView auxiliary
) {

   public static final String SCHEMA = "karate-test-flow-bug/v1";
   public static final String STATUS_DRAFT = "draft";
   public static final String UNTRIAGED = "UNTRIAGED";

   public BugDraft {
      schema = required("schema", schema);
      if (!SCHEMA.equals(schema)) {
         throw new IllegalArgumentException("bug schema must be " + SCHEMA);
      }
      bugId = required("bugId", bugId);
      if (!bugId.matches("BUG-[0-9A-F]{12,64}")) {
         throw new IllegalArgumentException("bugId must be BUG- followed by uppercase hex");
      }
      fingerprint = required("fingerprint", fingerprint);
      if (!fingerprint.matches("[0-9a-f]{64}")) {
         throw new IllegalArgumentException("fingerprint must be 64 lowercase hexadecimal");
      }
      if (!STATUS_DRAFT.equals(status)) {
         throw new IllegalArgumentException("a Bug draft must have status=draft");
      }
      classification = required("classification", classification);
      if (!"product-defect-candidate".equals(classification)) {
         throw new IllegalArgumentException(
            "a Bug draft classification must be product-defect-candidate");
      }
      title = required("title", title);
      summary = text(summary);
      requirementCriteria = copy("requirementCriteria", requirementCriteria);
      caseId = required("caseId", caseId);
      casePriority = text(casePriority);
      scriptRef = text(scriptRef);
      scenarioStableId = text(scenarioStableId);
      failedStep = text(failedStep);
      assertionId = text(assertionId);
      runId = text(runId);
      if (!"formal".equals(runType)) {
         throw new IllegalArgumentException("a Bug draft must bind runType=formal");
      }
      sourceDigest = digest("sourceDigest", sourceDigest);
      approvedCaseDigest = digest("approvedCaseDigest", approvedCaseDigest);
      firstSeen = text(firstSeen);
      lastSeen = text(lastSeen);
      regressionHistory = copy("regressionHistory", regressionHistory);
      environment = text(environment);
      target = text(target);
      provider = text(provider);
      protocol = text(protocol);
      browser = text(browser);
      mockDisclosure = text(mockDisclosure);
      preconditions = text(preconditions);
      approvedReproductionSteps = copy("approvedReproductionSteps",
         approvedReproductionSteps);
      automationReference = text(automationReference);
      expected = text(expected);
      actual = text(actual);
      failureMessage = text(failureMessage);
      evidence = copyEvidence(evidence);
      suppressionDisclosures = copy("suppressionDisclosures", suppressionDisclosures);
      if (!UNTRIAGED.equals(severity)) {
         throw new IllegalArgumentException("Bug severity must remain UNTRIAGED");
      }
      if (!UNTRIAGED.equals(priority)) {
         throw new IllegalArgumentException("Bug priority must remain UNTRIAGED");
      }
      owner = owner == null ? null : owner;
      externalTrackerKey = externalTrackerKey == null ? null : externalTrackerKey;
      auxiliary = auxiliary == null ? BugEvidence.AuxiliaryView.empty() : auxiliary;
   }

   public List<BugEvidence.Evidence> requiredEvidence() {
      List<BugEvidence.Evidence> required = new ArrayList<>();
      for (BugEvidence.Evidence value : evidence) {
         if (BugEvidence.isRequiredType(value.type())) {
            required.add(value);
         }
      }
      return List.copyOf(required);
   }

   /** Re-reads an already redacted local Bug draft for report re-export. */
   public static BugDraft fromMap(Map<String, Object> value) {
      Objects.requireNonNull(value, "value");
      List<BugEvidence.Evidence> evidence = new ArrayList<>();
      if (value.get("evidence") instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?> map) {
               evidence.add(new BugEvidence.Evidence(string(map.get("evidenceId")),
                  string(map.get("type")), string(map.get("origin")),
                  string(map.get("runId")), string(map.get("relativePath")),
                  string(map.get("sha256")), string(map.get("mediaType")),
                  string(map.get("description"))));
            }
         }
      }
      BugEvidence.AuxiliaryView auxiliary = BugEvidence.AuxiliaryView.empty();
      if (value.get("auxiliary") instanceof Map<?, ?> map) {
         Map<String, String> scope = new LinkedHashMap<>();
         if (map.get("regressionScope") instanceof Map<?, ?> rawScope) {
            rawScope.forEach((key, item) ->
               scope.put(String.valueOf(key), string(item)));
         }
         auxiliary = new BugEvidence.AuxiliaryView(string(map.get("inputSummary")),
            string(map.get("phenomenon")), strings(map.get("impactedModules")),
            strings(map.get("logTroubleshooting")), strings(map.get("sqlTroubleshooting")),
            strings(map.get("historicalBugs")), scope, string(map.get("riskLevel")),
            strings(map.get("hypotheses")), strings(map.get("manualReviewChecklist")));
      }
      return new BugDraft(string(value.get("schema")), string(value.get("bugId")),
         string(value.get("fingerprint")), string(value.get("status")),
         string(value.get("classification")), string(value.get("title")),
         string(value.get("summary")), strings(value.get("requirementCriteria")),
         string(value.get("caseId")), string(value.get("casePriority")),
         string(value.get("scriptRef")), string(value.get("scenarioStableId")),
         string(value.get("failedStep")), string(value.get("assertionId")),
         string(value.get("runId")), string(value.get("runType")),
         string(value.get("sourceDigest")), string(value.get("approvedCaseDigest")),
         string(value.get("firstSeen")), string(value.get("lastSeen")),
         strings(value.get("regressionHistory")), string(value.get("environment")),
         string(value.get("target")), string(value.get("provider")),
         string(value.get("protocol")), string(value.get("browser")),
         string(value.get("mockDisclosure")), string(value.get("preconditions")),
         strings(value.get("approvedReproductionSteps")),
         string(value.get("automationReference")), string(value.get("expected")),
         string(value.get("actual")), string(value.get("failureMessage")), evidence,
         strings(value.get("suppressionDisclosures")), string(value.get("severity")),
         string(value.get("priority")), value.get("owner") == null ? null
            : string(value.get("owner")), value.get("externalTrackerKey") == null ? null
            : string(value.get("externalTrackerKey")), auxiliary);
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("schema", schema);
      value.put("bugId", bugId);
      value.put("fingerprint", fingerprint);
      value.put("status", status);
      value.put("classification", classification);
      value.put("title", title);
      value.put("summary", summary);
      value.put("requirementCriteria", requirementCriteria);
      value.put("caseId", caseId);
      value.put("casePriority", casePriority);
      value.put("scriptRef", scriptRef);
      value.put("scenarioStableId", scenarioStableId);
      value.put("failedStep", failedStep);
      value.put("assertionId", assertionId);
      value.put("runId", runId);
      value.put("runType", runType);
      value.put("sourceDigest", sourceDigest);
      value.put("approvedCaseDigest", approvedCaseDigest);
      value.put("firstSeen", firstSeen);
      value.put("lastSeen", lastSeen);
      value.put("regressionHistory", regressionHistory);
      value.put("environment", environment);
      value.put("target", target);
      value.put("provider", provider);
      value.put("protocol", protocol);
      value.put("browser", browser);
      value.put("mockDisclosure", mockDisclosure);
      value.put("preconditions", preconditions);
      value.put("approvedReproductionSteps", approvedReproductionSteps);
      value.put("automationReference", automationReference);
      value.put("expected", expected);
      value.put("actual", actual);
      value.put("failureMessage", failureMessage);
      List<Map<String, Object>> links = new ArrayList<>();
      for (BugEvidence.Evidence item : evidence) {
         links.add(item.toMap());
      }
      value.put("evidence", links);
      value.put("suppressionDisclosures", suppressionDisclosures);
      value.put("severity", severity);
      value.put("priority", priority);
      value.put("owner", owner);
      value.put("externalTrackerKey", externalTrackerKey);
      value.put("auxiliary", auxiliary.toMap());
      return value;
   }

   public String markdown() {
      StringBuilder out = new StringBuilder();
      out.append("# ").append(bugId).append("｜").append(line(title)).append("\n\n");
      out.append("- status=").append(status).append('\n');
      out.append("- severity=").append(severity).append('\n');
      out.append("- priority=").append(priority).append('\n');
      out.append("- classification=").append(classification).append('\n');
      out.append("- fingerprint=").append(fingerprint).append('\n');
      out.append("- owner=").append(owner == null ? "" : owner).append('\n');
      out.append("- externalTrackerKey=")
         .append(externalTrackerKey == null ? "" : externalTrackerKey).append("\n\n");

      out.append("## 标准缺陷字段\n\n");
      field(out, "标题", title);
      field(out, "摘要", summary);
      field(out, "关联需求/验收标准", String.join("；", requirementCriteria));
      field(out, "用例", caseId + "（priority=" + casePriority + "）");
      field(out, "脚本", scriptRef);
      field(out, "场景", scenarioStableId);
      field(out, "失败步骤", failedStep);
      field(out, "断言", assertionId);
      field(out, "运行", runId + "（runType=" + runType + "）");
      field(out, "批准用例摘要", approvedCaseDigest);
      field(out, "最终源摘要", sourceDigest);
      field(out, "首次/最近出现", firstSeen + " → " + lastSeen);
      field(out, "回归历史", String.join("；", regressionHistory));
      field(out, "环境", environment);
      field(out, "目标/provider", target + " / " + provider);
      field(out, "协议/浏览器", protocol + " / " + browser);
      field(out, "mock 披露", mockDisclosure);
      field(out, "前置条件", preconditions);
      field(out, "批准的复现步骤", String.join("\n", approvedReproductionSteps));
      field(out, "自动化引用", automationReference);
      field(out, "已批准预期", expected);
      field(out, "真实实际", actual);
      field(out, "失败信息", failureMessage);
      field(out, "抑制/证据缺口披露", String.join("；", suppressionDisclosures));
      out.append('\n');

      out.append("## 正式证据\n\n");
      out.append("| 证据 ID | 类型 | 来源 | 运行 | 相对路径 | SHA-256 | 说明 |\n");
      out.append("| --- | --- | --- | --- | --- | --- | --- |\n");
      for (BugEvidence.Evidence item : requiredEvidence()) {
         out.append("| ").append(cell(item.evidenceId())).append(" | ")
            .append(cell(item.type())).append(" | ").append(cell(item.origin()))
            .append(" | ").append(cell(item.runId())).append(" | ")
            .append(cell(item.relativePath())).append(" | ").append(cell(item.sha256()))
            .append(" | ").append(cell(item.description())).append(" |\n");
      }
      out.append("\n## 补充证据（保留来源，不替代正式证据）\n\n");
      boolean supplement = false;
      for (BugEvidence.Evidence item : evidence) {
         if (BugEvidence.isRequiredType(item.type())) {
            continue;
         }
         supplement = true;
         out.append("- ").append(item.type()).append(" [origin=").append(item.origin())
            .append("] ").append(item.description());
         if (!item.relativePath().isBlank()) {
            out.append("（").append(item.relativePath()).append("）");
         }
         out.append('\n');
      }
      if (!supplement) {
         out.append("- 无\n");
      }
      out.append('\n');

      out.append("## 辅助分析视图（假设，不是当前缺陷事实）\n\n");
      out.append("### 输入摘要\n\n").append(auxLine(auxiliary.inputSummary())).append("\n\n");
      out.append("### 问题现象\n\n").append(auxLine(auxiliary.phenomenon())).append("\n\n");
      auxBullets(out, "影响模块", auxiliary.impactedModules());
      auxBullets(out, "日志排查建议", auxiliary.logTroubleshooting());
      auxBullets(out, "SQL 排查建议", auxiliary.sqlTroubleshooting());
      auxBullets(out, "历史 Bug 关联", auxiliary.historicalBugs());
      out.append("### 回归范围（必测/建议测/抽测）\n\n");
      for (Map.Entry<String, String> entry : auxiliary.regressionScope().entrySet()) {
         out.append("- ").append(auxLine(bucketLabel(entry.getKey()))).append("：")
            .append(auxLine(entry.getValue())).append('\n');
      }
      if (auxiliary.regressionScope().isEmpty()) {
         out.append("- 无\n");
      }
      out.append("\n### 风险等级\n\n").append(auxLine(auxiliary.riskLevel())).append("\n\n");
      auxBullets(out, "待验证假设", auxiliary.hypotheses());
      auxBullets(out, "人工复核点", auxiliary.manualReviewChecklist());
      out.append("## 人工复核\n\n");
      out.append("- [ ] 已人工复核（本草稿初始未复核；复核不授权外发、tracker 写入或规则库更新）\n");
      return out.toString();
   }

   private static String bucketLabel(String key) {
      return switch (key) {
         case "mustTest" -> "必测";
         case "suggested" -> "建议测";
         case "sampled" -> "抽测";
         default -> key;
      };
   }

   private static void auxBullets(StringBuilder out, String heading, List<String> values) {
      out.append("### ").append(heading).append("\n\n");
      if (values.isEmpty()) {
         out.append("- 无\n\n");
         return;
      }
      for (String value : values) {
         out.append("- ").append(auxLine(value)).append('\n');
      }
      out.append('\n');
   }

   /**
    * User-supplied auxiliary text is untrusted: escape HTML metacharacters in addition to the
    * normal Markdown line/table handling. This mirrors the analysis report's escaping.
    */
   private static String auxLine(String value) {
      if (value == null) {
         return "";
      }
      return line(value)
         .replace("&", "&amp;")
         .replace("<", "&lt;")
         .replace(">", "&gt;")
         .replace("|", "\\|");
   }

   private static void field(StringBuilder out, String label, String value) {
      out.append("- **").append(label).append("**: ").append(value).append('\n');
   }

   private static String line(String value) {
      return value == null ? "" : value.replace('\n', ' ').replace('\r', ' ').trim();
   }

   private static String cell(String value) {
      return line(value).replace("|", "\\|");
   }

   private static List<BugEvidence.Evidence> copyEvidence(List<BugEvidence.Evidence> values) {
      List<BugEvidence.Evidence> copy = new ArrayList<>(Objects.requireNonNull(values, "evidence"));
      for (BugEvidence.Evidence value : copy) {
         Objects.requireNonNull(value, "evidence must not contain null values");
      }
      return List.copyOf(copy);
   }

   private static List<String> copy(String name, List<String> values) {
      List<String> copy = new ArrayList<>(values == null ? List.of() : values);
      for (String value : copy) {
         if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not contain blank values");
         }
      }
      return List.copyOf(copy);
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
      return value;
   }

   private static String digest(String name, String value) {
      String text = text(value);
      if (!text.matches("[0-9a-f]{64}")) {
         throw new IllegalArgumentException(name + " must be 64 lowercase hexadecimal");
      }
      return text;
   }

   private static String string(Object value) {
      return value instanceof String text ? text : "";
   }

   private static List<String> strings(Object value) {
      List<String> values = new ArrayList<>();
      if (value instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof String text && !text.isBlank()) {
               values.add(text);
            }
         }
      }
      return List.copyOf(values);
   }

   private static String text(String value) {
      return value == null ? "" : value;
   }
}
