package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.common.ReportHtmlBuilder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.json.JsonMapper;

/**
 * Static, confined HTML rendering for the offline design report.
 *
 * <p>Every untrusted value is HTML-escaped and the complete portable JSON payload is embedded as
 * escaped, non-executable JSON data. The page loads no script, remote resource or storage lookup;
 * it cannot approve, execute or restore an execution result. {@link ReportHtmlBuilder} supplies the
 * HTML escaping and script-data escaping so this writer does not invent another templating or
 * sanitisation system.</p>
 */
public final class StaticHtmlWriter {

   static final String TEMPLATE =
      "META-INF/karate/test-flow/viewer/design-report.html";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private StaticHtmlWriter() {
   }

   public static byte[] render(Map<String, Object> payload) {
      Objects.requireNonNull(payload, "payload");
      String template = ReportHtmlBuilder.a(TEMPLATE);
      String title = "测试设计报告 — " + text(payload.get("flowId"));
      return template
         .replace("{{TITLE}}", html(title))
         .replace("{{SUMMARY}}", summary(payload))
         .replace("{{EVIDENCE}}", evidence(payload))
         .replace("{{CASES}}", cases(payload, true))
         .replace("{{CANDIDATES}}", cases(payload, false))
         .replace("{{ANALYSIS}}", analysis(payload))
         .replace("{{VIEWS}}", views(payload))
         .replace("{{DATA}}", safeJson(payload))
         .getBytes(StandardCharsets.UTF_8);
   }

   private static String summary(Map<String, Object> payload) {
      Map<String, Object> requirements = map(payload.get("requirements"));
      Map<String, Object> design = map(payload.get("design"));
      Map<String, Object> counts = map(payload.get("counts"));
      Map<String, Object> audit = map(payload.get("audit"));
      StringBuilder out = new StringBuilder();
      out.append("<section class=\"summary\" aria-label=\"摘要\">\n<h2>摘要</h2>\n<ul>\n");
      item(out, "流程", text(payload.get("flowId")));
      item(out, "R 审批", text(requirements.get("approvalId")));
      item(out, "R 定义摘要", text(requirements.get("digest")));
      item(out, "设计尝试", text(design.get("attemptId")));
      item(out, "证据等级", text(design.get("evidenceLevel")));
      item(out, "Canonical SHA-256", text(design.get("canonicalSha256")));
      item(out, "定义摘要", text(design.get("canonicalDefinitionDigest")));
      item(out, "用例计数", "正式 " + text(counts.get("formal"))
         + " / 候选（未批准） " + text(counts.get("candidate"))
         + " / 分析行 " + text(counts.get("analysis")));
      item(out, "审计", text(audit.get("admission")) + " (" + text(audit.get("auditId")) + ")");
      item(out, "语义评估", text(audit.get("semanticEvaluationStatus")));
      out.append("</ul>\n</section>\n");
      return out.toString();
   }

   private static String evidence(Map<String, Object> payload) {
      StringBuilder out = new StringBuilder();
      out.append("<section aria-label=\"证据\">\n<h2>证据来源</h2>\n");
      List<?> hashes = list(payload.get("sourceHashes"));
      if (hashes.isEmpty()) {
         out.append("<p class=\"empty\">无记录</p>\n");
      } else {
         out.append("<table>\n<thead><tr><th>路径</th><th>SHA-256</th><th>大小</th></tr></thead>\n<tbody>\n");
         for (Object element : hashes) {
            Map<String, Object> row = map(element);
            out.append("<tr><td>").append(html(text(row.get("path"))))
               .append("</td><td><code>").append(html(text(row.get("sha256"))))
               .append("</code></td><td>").append(html(text(row.get("size"))))
               .append("</td></tr>\n");
         }
         out.append("</tbody>\n</table>\n");
      }
      List<?> links = list(payload.get("evidenceLinks"));
      if (!links.isEmpty()) {
         out.append("<h3>相对证据链接</h3>\n<ul>\n");
         for (Object element : links) {
            Map<String, Object> link = map(element);
            String href = text(link.get("href"));
            out.append("<li>");
            if (Boolean.TRUE.equals(link.get("safe")) && !href.isBlank()) {
               out.append("<a href=\"").append(attr(href)).append("\">")
                  .append(html(text(link.get("sourceId")))).append("</a>");
            } else {
               out.append("<span>").append(html(text(link.get("sourceId"))))
                  .append("</span> <em>unsafe link omitted</em>");
            }
            out.append(' ').append(html(text(link.get("section"))));
            String changeId = text(link.get("changeId"));
            if (!changeId.isEmpty()) {
               out.append(" (").append(html(changeId)).append(")");
            }
            out.append("</li>\n");
         }
         out.append("</ul>\n");
      }
      out.append("</section>\n");
      return out.toString();
   }

   private static String cases(Map<String, Object> payload, boolean formal) {
      String heading = formal ? "正式用例" : "候选（未批准）";
      StringBuilder out = new StringBuilder();
      out.append("<section aria-label=\"").append(attr(heading)).append("\">\n<h2>")
         .append(html(heading)).append("</h2>\n");
      int rendered = 0;
      for (Object element : list(payload.get("cases"))) {
         Map<String, Object> value = map(element);
         boolean candidate = "candidate".equals(value.get("caseSet"));
         if (candidate == formal) {
            continue;
         }
         rendered++;
         out.append("<article class=\"case ").append(formal ? "formal" : "candidate")
            .append("\">\n<h3><span class=\"case-id\">").append(html(text(value.get("caseId"))))
            .append("</span> ").append(html(text(value.get("title"))))
            .append("<span class=\"badge ").append(formal ? "formal" : "candidate").append("\">")
            .append(formal ? "正式" : "候选（未批准）").append("</span></h3>\n<dl>\n");
         detail(out, "模块", text(value.get("module")));
         detail(out, "优先级", text(value.get("priority")));
         detail(out, "前置条件", text(value.get("preconditions")));
         detail(out, "测试步骤", text(value.get("steps")));
         detail(out, "预期结果", text(value.get("expectedResult")));
         detail(out, "执行结果（执行投影）", text(value.get("executionResult")));
         if (candidate) {
            detail(out, "缺口", text(value.get("gap")));
         }
         out.append("</dl>\n");
         List<?> links = list(value.get("traceability"));
         if (!links.isEmpty()) {
            out.append("<table><thead><tr><th>需求准则</th><th>测试点</th><th>计划断言</th></tr></thead><tbody>\n");
            for (Object item : links) {
               Map<String, Object> link = map(item);
               out.append("<tr><td>").append(html(text(link.get("requirementCriterion"))))
                  .append("</td><td>").append(html(text(link.get("testPointId"))))
                  .append("</td><td>").append(html(join(link.get("plannedAssertions"))))
                  .append("</td></tr>\n");
            }
            out.append("</tbody></table>\n");
         }
         automation(out, map(map(value.get("metadata")).get("automation")));
         out.append("</article>\n");
      }
      if (rendered == 0) {
         out.append("<p class=\"empty\">无</p>\n");
      }
      out.append("</section>\n");
      return out.toString();
   }

   private static void automation(StringBuilder out, Map<String, Object> automation) {
      if (automation.isEmpty()) {
         return;
      }
      out.append("<h4>自动化元数据</h4>\n<dl>\n");
      for (String key : List.of("candidate", "layer", "status", "reason",
            "script_ref", "evidence_ref")) {
         detail(out, key, text(automation.get(key)));
      }
      out.append("</dl>\n");
   }

   private static String analysis(Map<String, Object> payload) {
      StringBuilder out = new StringBuilder();
      out.append("<section aria-label=\"分析记录\">\n<h2>分析记录（不是用例）</h2>\n");
      List<?> rows = list(payload.get("analysis"));
      if (rows.isEmpty()) {
         out.append("<p class=\"empty\">无</p>\n");
      } else {
         out.append("<table>\n<thead><tr><th>来源 Sheet</th><th>来源行</th>")
            .append("<th>来源列</th><th>值</th></tr></thead>\n<tbody>\n");
         for (Object element : rows) {
            Map<String, Object> row = map(element);
            out.append("<tr><td>").append(html(text(row.get("sheet"))))
               .append("</td><td>").append(html(text(row.get("row"))))
               .append("</td><td>").append(html(text(row.get("column"))))
               .append("</td><td>").append(html(text(row.get("value"))))
               .append("</td></tr>\n");
         }
         out.append("</tbody>\n</table>\n");
      }
      out.append("</section>\n");
      return out.toString();
   }

   private static String views(Map<String, Object> payload) {
      StringBuilder out = new StringBuilder();
      out.append("<section aria-label=\"视图\">\n<h2>套件与自动化视图</h2>\n");
      List<?> views = list(payload.get("views"));
      if (views.isEmpty()) {
         out.append("<p class=\"empty\">无</p>\n");
      } else {
         out.append("<ul>\n");
         for (Object element : views) {
            Map<String, Object> view = map(element);
            out.append("<li><strong>").append(html(text(view.get("name"))))
               .append("</strong> (").append(html(text(view.get("kind")))).append("): ")
               .append(html(join(view.get("caseIds")))).append("</li>\n");
         }
         out.append("</ul>\n");
      }
      out.append("</section>\n");
      return out.toString();
   }

   private static void item(StringBuilder out, String label, String value) {
      out.append("<li><strong>").append(html(label)).append("</strong>: ")
         .append(html(value)).append("</li>\n");
   }

   private static void detail(StringBuilder out, String label, String value) {
      out.append("<dt>").append(html(label)).append("</dt><dd>")
         .append(html(value)).append("</dd>\n");
   }

   private static String join(Object value) {
      List<String> parts = new ArrayList<>();
      for (Object element : list(value)) {
         parts.add(String.valueOf(element));
      }
      return String.join(", ", parts);
   }

   private static String safeJson(Map<String, Object> payload) {
      String json = MAPPER.writeValueAsString(payload);
      StringBuilder escaped = new StringBuilder(json.length() + 32);
      for (int index = 0; index < json.length(); index++) {
         char ch = json.charAt(index);
         switch (ch) {
            case '&' -> escaped.append("\\u0026");
            case '<' -> escaped.append("\\u003c");
            case '>' -> escaped.append("\\u003e");
            case '\u2028' -> escaped.append("\\u2028");
            case '\u2029' -> escaped.append("\\u2029");
            default -> escaped.append(ch);
         }
      }
      return ReportHtmlBuilder.c(escaped.toString());
   }

   private static String html(String value) {
      return ReportHtmlBuilder.b(value);
   }

   private static String attr(String value) {
      return html(value).replace("\"", "&quot;").replace("'", "&#39;");
   }

   private static String text(Object value) {
      return value == null ? "" : String.valueOf(value);
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> map(Object value) {
      if (value instanceof Map<?, ?> map) {
         return (Map<String, Object>) map;
      }
      return Map.of();
   }

   private static List<?> list(Object value) {
      return value instanceof List<?> list ? list : List.of();
   }
}
