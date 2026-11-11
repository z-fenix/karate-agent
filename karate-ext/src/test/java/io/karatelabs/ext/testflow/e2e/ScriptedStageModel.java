package io.karatelabs.ext.testflow.e2e;

import io.karatelabs.common.Json;
import io.karatelabs.ext.agent.llm.*;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.clarification.ClarificationFixtures;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import tools.jackson.databind.json.JsonMapper;

/** Only model responses are doubled. Actual Stage tools write/validate every candidate artifact. */
final class ScriptedStageModel implements LlmClient {
   private final String origin;
   private final List<Map<String, Object>> receipts = new ArrayList<>();
   private int next;
   private String repairCandidate;

   void repairCandidate(String source) { this.repairCandidate = source; }
   int repairRequests() { return Math.max(0, next-3); }

   ScriptedStageModel(String origin) { this.origin = origin; }
   List<Map<String, Object>> receipts() { return List.copyOf(receipts); }

   @Override public LlmResponse a(List<LlmMessage> messages, String systemPrompt, Consumer<String> chunks) {
      List<String> imageDigests = new ArrayList<>();
      StringBuilder text = new StringBuilder();
      for (LlmMessage message : messages) {
         text.append(message.text()).append('\n');
         for (LlmMessage.Part part : message.parts()) {
            if (part.isImage()) imageDigests.add(Sha256.a(Base64.getDecoder().decode(part.base64())));
         }
      }
      receipts.add(Map.of("request", next + 1, "systemPromptSha256", Sha256.a(systemPrompt),
         "packagedResources", systemPrompt.lines().filter(line -> line.contains("Packaged stage resource:")).toList(),
         "deliveredImages", imageDigests, "sourceMarkdownDelivered", text.toString().contains("# Local Showcase v1")));
      String script = switch (next++) {
         case 0 -> "Doc.inspectImage('EV-001');";
         case 1 -> write("clarification-report.json", clarification()) + "Stage.finish('clarification candidate');";
         case 2 -> write("design-candidate.json", Json.parseStrict(DesignFixtures.candidateJson("L2", cases(origin))))
            + "Stage.finish('design candidate');";
         case 3 -> {
            if (repairCandidate == null) throw new IllegalStateException("no recorded repair candidate configured");
            yield write("repair-candidate.json", Map.of("source", repairCandidate)) + "Stage.finish('recorded wait-only candidate');";
         }
         default -> throw new IllegalStateException("unrecorded stage/model request; no evidence or approval can be synthesized");
      };
      return LlmResponse.builder().text("```js\n" + script + "\n```")
         .finishReason(LlmResponse.FinishReason.END_TURN).inputTokens(1).outputTokens(1).build();
   }

   private static String write(String path, Object value) {
      String json = Json.of(value).toStringPretty();
      return "Stage.writeOutput('" + path + "', " + JsonMapper.builder().build().writeValueAsString(json) + ");";
   }

   private Map<String, Object> clarification() {
      Map<String, Object> report = ClarificationFixtures.baseReport();
      report.put("report_meta", Map.of("requirement_name", "Local Showcase", "source_name", "docs/requirements.md",
         "generated_at", "2026-11-12T00:00:00Z"));
      report.put("admission", ClarificationFixtures.admission("不建议开测", false, true, "Q001 missing-input behavior needs human confirmation"));
      Map<String, Object> understanding = new LinkedHashMap<>();
      understanding.put("business_goal", "Show the approved arithmetic result without external dependencies");
      understanding.put("roles", "anonymous local reader");
      understanding.put("entry_path", origin + "/api/sum and " + origin + "/showcase");
      understanding.put("operation_object", "local read-only arithmetic showcase");
      understanding.put("main_flow", "GET sum and view Total: 5");
      understanding.put("success_result", "200 plus the approved result");
      understanding.put("failure_result", "400 error missing, no writes");
      understanding.put("design_evidence", DesignFixtures.designEvidence("L2", List.of("Showcase"),
         DesignFixtures.coverageGeneral("Showcase"), List.of(), List.of(), List.of()));
      report.put("requirement_understanding", understanding);
      report.put("confirmed_items", List.of(
         item("C001", "GET /api/sum?a=2&b=3 returns HTTP 200 and JSON code 0, total 5", 9),
         item("C002", "GET /api/sum?a=0&b=0 returns HTTP 200 and JSON code 0, total 0", 10),
         item("C003", "GET /api/sum without inputs returns HTTP 400 and JSON code 4001, error missing", 11),
         item("C004", "GET /showcase displays Total: 5 at #total", 17)));
      report.put("questions", List.of(ClarificationFixtures.question("Q001", "主流程",
         "Do missing inputs return 400 error missing rather than zero?", "Showcase", "P0",
         "⛔ BLOCKING", "", "", ClarificationFixtures.resolution("open", "", ""))));
      return report;
   }

   private static Map<String, Object> item(String id, String rule, int line) {
      return ClarificationFixtures.confirmedItem(id, rule, "docs/requirements.md#L" + line, "Showcase", "documented rule; Q001 remains a separate blocking question");
   }

   static List<CanonicalCase> cases(String origin) {
      List<CanonicalCase> cases = new ArrayList<>();
      cases.add(api("API-RED", "Approved sum of 2 and 3", "REQ-C001/criterion-1", origin,
         "/api/sum?a=2&b=3", "status 200", "body.total 5", "TP-GEN-MAIN"));
      cases.add(api("API-BOUNDARY", "Zero lower boundary", "REQ-C002/criterion-1", origin,
         "/api/sum?a=0&b=0", "status 200", "body.total 0", "TP-GEN-BOUNDARY"));
      cases.add(api("API-INVALID", "Missing inputs rejected", "REQ-C003/criterion-1", origin,
         "/api/sum", "status 400", "body.error missing", "TP-GEN-NEG"));
      Map<String, Object> web = metadata("REQ-C004/criterion-1", origin + "/showcase", "web", "ui", "TP-GEN-MAIN");
      web.put("assertionPlan", List.of("ASSERT-TOTAL text \"Total: 5\" at \"#total\"", "REQ-C004/criterion-1"));
      cases.add(new CanonicalCase("WEB-001", "Showcase", "Desktop total", "Owned isolated Chrome, no recording",
         "1. Open " + origin + "/showcase", "1. #total displays Total: 5", "P1", "未执行", "formal", null, web));
      Map<String, Object> mobile = metadata("REQ-C004/criterion-1", "deferred", "mobile", "none", "TP-GEN-MAIN");
      mobile.put("automation", Map.of("candidate", "no", "layer", "none", "status", "not_implemented",
         "reason", "native mobile deferred", "script_ref", "", "evidence_ref", ""));
      cases.add(new CanonicalCase("MOBILE-DEFERRED", "Showcase", "Native mobile deferred", "No device or driver",
         "1. Review deferred scope", "1. No mobile execution claimed", "待确认", "未执行", "candidate",
         "Native mobile driver/device/environment are not approved in Task6a", mobile));
      return cases;
   }

   private static CanonicalCase api(String id, String title, String criterion, String origin, String path,
                                    String status, String body, String point) {
      Map<String, Object> metadata = metadata(criterion, origin, "api", "api", point);
      String code = "API-INVALID".equals(id) ? "business.code 4001" : "business.code 0";
      metadata.put("assertionPlan", List.of("GET " + origin + path, status, code, body, criterion));
      return new CanonicalCase(id, "Showcase", title, "Read-only test-owned loopback service",
         "1. GET " + origin + path, "1. " + status + "\n2. " + code + "\n3. " + body, "P1", "未执行", "formal", null, metadata);
   }

   private static Map<String, Object> metadata(String criterion, String target, String surface, String layer, String point) {
      Map<String, Object> metadata = new LinkedHashMap<>();
      metadata.put("requirementCriteria", List.of(criterion));
      metadata.put("testPointIds", List.of("TP-MODULE-Showcase", point));
      metadata.put("sourceCitations", List.of(Map.of("sourceId", "docs/requirements.md", "version", "v1",
         "section", "Local Showcase", "changeId", "LOCAL-001", "rule", "documented local arithmetic contract", "effective", true)));
      metadata.put("sourceVersions", List.of("v1"));
      metadata.put("changeIds", List.of("LOCAL-001"));
      metadata.put("priorityRationale", "Read-only local showcase functional coverage");
      metadata.put("protocol", "api".equals(surface) ? "rest" : "http");
      metadata.put("surface", surface);
      metadata.put("target", target);
      metadata.put("fixtures", List.of("owned loopback HTTP+HTML SUT"));
      metadata.put("assertionPlan", List.of(criterion));
      metadata.put("oracle", "docs/requirements.md");
      metadata.put("mockPolicy", "none");
      metadata.put("destructive", false);
      metadata.put("evidencePlan", List.of("exact saved source authoring validation", "independent formal run", "Runner native reports"));
      metadata.put("caseType", "api".equals(surface) ? "api" : "ui");
      metadata.put("automation", Map.of("candidate", "yes", "layer", layer, "status", "not_implemented",
         "reason", "approved local deterministic automation candidate", "script_ref", "", "evidence_ref", ""));
      return metadata;
   }

   @Override public LlmProvider a() { return LlmProvider.OPENAI; }
   @Override public String b() { return "scripted-local-stage-only"; }
   @Override public void c() { }
   @Override public void close() { }
}
