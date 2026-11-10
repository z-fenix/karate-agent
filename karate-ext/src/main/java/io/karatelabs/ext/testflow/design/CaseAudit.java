package io.karatelabs.ext.testflow.design;

import io.karatelabs.common.Json;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Machine-readable, read-only case audit conclusion.
 *
 * <p>{@link #admission()} is exactly one of {@code 可执行}, {@code 修订后可执行},
 * {@code 不可执行} or {@code 证据不足}. Deterministic structural findings are reported separately
 * from {@link SemanticEvaluation}; a live-model semantic judgement is never claimed as a
 * deterministic PASS. The audit never edits case IDs, cases, product answers, execution results or
 * bugs.</p>
 */
public record CaseAudit(
   String schema,
   String flowId,
   String auditId,
   String admission,
   String digest,
   List<Finding> findings,
   List<String> evidenceLimitations,
   List<String> unresolvedItems,
   List<SuggestedRevision> suggestedRevisions,
   SemanticEvaluation semanticEvaluation
) {

   public static final String SCHEMA = "karate-test-flow-case-audit/v1";

   public static final String ADMISSIBLE = "可执行";
   public static final String REVISION_ADMISSIBLE = "修订后可执行";
   public static final String NOT_ADMISSIBLE = "不可执行";
   public static final String INSUFFICIENT = "证据不足";
   public static final Set<String> ADMISSIONS =
      Set.of(ADMISSIBLE, REVISION_ADMISSIBLE, NOT_ADMISSIBLE, INSUFFICIENT);

   public static final String SEVERITY_BLOCKING = "blocking";
   public static final String SEVERITY_NON_BLOCKING = "non_blocking";

   public CaseAudit {
      schema = schema == null ? SCHEMA : schema;
      flowId = required("flowId", flowId);
      auditId = required("auditId", auditId);
      if (!ADMISSIONS.contains(admission)) {
         throw new IllegalArgumentException("admission must be one of " + ADMISSIONS
            + ", not " + admission);
      }
      digest = required("digest", digest);
      findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
      evidenceLimitations = List.copyOf(
         Objects.requireNonNull(evidenceLimitations, "evidenceLimitations"));
      unresolvedItems = List.copyOf(Objects.requireNonNull(unresolvedItems, "unresolvedItems"));
      suggestedRevisions = List.copyOf(
         Objects.requireNonNull(suggestedRevisions, "suggestedRevisions"));
      Objects.requireNonNull(semanticEvaluation, "semanticEvaluation");
   }

   public boolean admissible() {
      return ADMISSIBLE.equals(admission);
   }

   public List<Finding> blockingFindings() {
      return findings.stream().filter(Finding::blocking).toList();
   }

   public List<Finding> nonBlockingFindings() {
      return findings.stream().filter(finding -> !finding.blocking()).toList();
   }

   /** Every non-blocking finding must be explicitly accepted by the T approval. */
   public List<String> nonBlockingFindingIds() {
      return nonBlockingFindings().stream().map(Finding::findingId).toList();
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("schema", schema);
      value.put("flowId", flowId);
      value.put("auditId", auditId);
      value.put("admission", admission);
      value.put("digest", digest);
      List<Map<String, Object>> findingRows = new ArrayList<>();
      for (Finding finding : findings) {
         findingRows.add(finding.toMap());
      }
      value.put("findings", findingRows);
      value.put("evidenceLimitations", evidenceLimitations);
      value.put("unresolvedItems", unresolvedItems);
      List<Map<String, Object>> revisions = new ArrayList<>();
      for (SuggestedRevision revision : suggestedRevisions) {
         revisions.add(revision.toMap());
      }
      value.put("suggestedRevisions", revisions);
      value.put("semanticEvaluation", semanticEvaluation.toMap());
      return value;
   }

   public String markdown() {
      StringBuilder out = new StringBuilder();
      out.append("# 用例质量审计\n\n");
      out.append("- 流程: ").append(flowId).append('\n');
      out.append("- 审计: ").append(auditId).append('\n');
      out.append("- 结论: ").append(admission).append('\n');
      out.append("- 定义摘要: ").append(digest).append('\n');
      out.append("- 语义评估: ").append(semanticEvaluation.status())
         .append(" (").append(semanticEvaluation.reason()).append(")\n\n");
      out.append("## 证据限制\n\n");
      if (evidenceLimitations.isEmpty()) {
         out.append("- 无\n");
      } else {
         for (String limitation : evidenceLimitations) {
            out.append("- ").append(limitation).append('\n');
         }
      }
      out.append("\n## 发现\n\n");
      if (findings.isEmpty()) {
         out.append("- 无\n");
      } else {
         for (Finding finding : findings) {
            out.append("- [").append(finding.findingId()).append("] ")
               .append(finding.severity()).append(' ')
               .append(finding.code());
            if (!finding.caseId().isBlank()) {
               out.append(" (").append(finding.caseId()).append(')');
            }
            out.append(": ").append(finding.message()).append('\n');
            if (!finding.suggestion().isBlank()) {
               out.append("  - 建议: ").append(finding.suggestion()).append('\n');
            }
         }
      }
      out.append("\n## 未解决项\n\n");
      if (unresolvedItems.isEmpty()) {
         out.append("- 无\n");
      } else {
         for (String item : unresolvedItems) {
            out.append("- ").append(item).append('\n');
         }
      }
      out.append("\n## 建议修订\n\n");
      if (suggestedRevisions.isEmpty()) {
         out.append("- 无\n");
      } else {
         for (SuggestedRevision revision : suggestedRevisions) {
            out.append("- ").append(revision.caseId()).append(' ')
               .append(revision.action()).append(": ").append(revision.rationale()).append('\n');
         }
      }
      return out.toString();
   }

   public static CaseAudit from(Map<String, Object> raw) {
      if (!SCHEMA.equals(raw.get("schema"))) {
         throw new IllegalArgumentException("unsupported case audit schema: " + raw.get("schema"));
      }
      List<Finding> findings = new ArrayList<>();
      for (Object element : list(raw.get("findings"))) {
         if (element instanceof Map<?, ?> map) {
            findings.add(Finding.from(map));
         }
      }
      List<SuggestedRevision> revisions = new ArrayList<>();
      for (Object element : list(raw.get("suggestedRevisions"))) {
         if (element instanceof Map<?, ?> map) {
            revisions.add(SuggestedRevision.from(map));
         }
      }
      Map<String, Object> semantic = map(raw.get("semanticEvaluation"));
      return new CaseAudit(text(raw.get("schema")), text(raw.get("flowId")),
         text(raw.get("auditId")), text(raw.get("admission")), text(raw.get("digest")),
         findings, strings(raw.get("evidenceLimitations")), strings(raw.get("unresolvedItems")),
         revisions, new SemanticEvaluation(text(semantic.get("status")),
            text(semantic.get("reason"))));
   }

   public record Finding(
      String findingId,
      String caseId,
      String code,
      String severity,
      String message,
      String evidence,
      String suggestion
   ) {

      public Finding {
         findingId = required("findingId", findingId);
         caseId = caseId == null ? "" : caseId;
         code = required("code", code);
         if (!SEVERITY_BLOCKING.equals(severity) && !SEVERITY_NON_BLOCKING.equals(severity)) {
            throw new IllegalArgumentException("severity must be blocking or non_blocking");
         }
         message = message == null ? "" : message;
         evidence = evidence == null ? "" : evidence;
         suggestion = suggestion == null ? "" : suggestion;
      }

      public boolean blocking() {
         return SEVERITY_BLOCKING.equals(severity);
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("findingId", findingId);
         value.put("caseId", caseId);
         value.put("code", code);
         value.put("severity", severity);
         value.put("message", message);
         value.put("evidence", evidence);
         value.put("suggestion", suggestion);
         return value;
      }

      private static Finding from(Map<?, ?> raw) {
         return new Finding(text(raw.get("findingId")), text(raw.get("caseId")),
            text(raw.get("code")), text(raw.get("severity")), text(raw.get("message")),
            text(raw.get("evidence")), text(raw.get("suggestion")));
      }
   }

   public record SuggestedRevision(String findingId, String caseId, String action,
                                   String rationale) {

      public SuggestedRevision {
         findingId = findingId == null ? "" : findingId;
         caseId = caseId == null ? "" : caseId;
         action = required("action", action);
         rationale = rationale == null ? "" : rationale;
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("findingId", findingId);
         value.put("caseId", caseId);
         value.put("action", action);
         value.put("rationale", rationale);
         return value;
      }

      private static SuggestedRevision from(Map<?, ?> raw) {
         return new SuggestedRevision(text(raw.get("findingId")), text(raw.get("caseId")),
            text(raw.get("action")), text(raw.get("rationale")));
      }
   }

   /**
    * Live-model semantic evaluation result. Only a controlled real-model harness can change this
    * from {@link #NOT_RUN}; deterministic structural checks are a separate, deterministic result.
    */
   public record SemanticEvaluation(String status, String reason) {

      public static final String NOT_RUN = "NOT_RUN";

      public SemanticEvaluation {
         status = required("status", status);
         reason = reason == null ? "" : reason;
      }

      public static SemanticEvaluation unavailable() {
         return new SemanticEvaluation(NOT_RUN,
            "EVALUATION_UNAVAILABLE: no controlled live-model semantic evaluation harness is "
               + "configured; deterministic structural checks do not prove business correctness");
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("status", status);
         value.put("reason", reason);
         return value;
      }
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
      return value;
   }

   private static String text(Object value) {
      return value instanceof String text ? text : "";
   }

   private static List<?> list(Object value) {
      return value instanceof List<?> list ? list : List.of();
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> map(Object value) {
      if (!(value instanceof Map<?, ?> raw)) {
         return Map.of();
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      raw.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }

   private static List<String> strings(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<String> copy = new ArrayList<>();
      for (Object element : new LinkedHashSet<>(list)) {
         if (element instanceof String text) {
            copy.add(text);
         }
      }
      return List.copyOf(copy);
   }
}
