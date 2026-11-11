package io.karatelabs.ext.testflow.analysis.linkage;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.analysis.AnalysisBlockedException;
import io.karatelabs.ext.testflow.analysis.AnalysisEnvelope;
import io.karatelabs.ext.testflow.analysis.AnalysisKind;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import io.karatelabs.ext.testflow.analysis.AnalysisResult;
import io.karatelabs.ext.testflow.analysis.AuxiliaryAnalysisService;
import io.karatelabs.ext.testflow.analysis.bug.BugAnalysisProjection;
import io.karatelabs.ext.testflow.analysis.log.LogProjection;
import io.karatelabs.ext.testflow.analysis.regression.RegressionProjection;
import io.karatelabs.ext.testflow.analysis.sql.SqlProjection;
import io.karatelabs.ext.testflow.bug.BugDraftService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The fixed-order linkage composition (§9.10.6).
 *
 * <p>Linkage is used only when one genuinely related formal failure needs all four analyses. It
 * invokes the child services in exactly {@code Bug → Log → SQL → Regression} order. Every child
 * keeps its own input gate, evidence origins, stop condition, reasoning and independently readable
 * report; the linkage output is a separate index that references those reports by id/digest. An
 * upstream report is never evidence for a downstream child and never skips its gate. Missing any
 * mandatory child input or report leaves {@code linkageStatus=incomplete}. The optional Prompt
 * branch is a fifth, non-mandatory check of the Bug-analysis prompt only; it cannot affect the
 * mandatory status, business case results or create product Bugs.</p>
 */
public final class LinkageWorkflow {

   private final AuxiliaryAnalysisService analyses;

   public LinkageWorkflow(Path projectRoot) {
      this.analyses = new AuxiliaryAnalysisService(projectRoot);
   }

   /** Runs the linkage composition and returns the persisted linkage index report. */
   public AnalysisReport analyze(LinkageInput input) {
      Objects.requireNonNull(input, "input");
      AnalysisResult result = analyses.analyze(input.toRequest());
      return result.report();
   }

   /**
    * Deterministically prepares a linkage index. It runs the mandatory child workflows in fixed
    * order under their own gates, records every child outcome (including blocked/missing children)
    * and derives the module/risk consistency findings before the common service persists the
    * index. It never substitutes one aggregate narrative for the child reports.
    */
   public static Prepared prepare(Path projectRoot, AnalysisRequest request) {
      Objects.requireNonNull(projectRoot, "projectRoot");
      Objects.requireNonNull(request, "request");
      LinkageInput input = LinkageInput.from(request);
      AuxiliaryAnalysisService children = new AuxiliaryAnalysisService(projectRoot);
      String base = input.flowId() == null ? "linkage-" + UUID.randomUUID() : input.flowId();
      String childPrefix = "linkage-" + Sha256.a(base).substring(0, 16);

      List<LinkageProjection.ChildReport> reports = new ArrayList<>();
      List<String> missing = new ArrayList<>();
      List<Map<String, Object>> evidence = new ArrayList<>();
      Map<String, AnalysisReport> childReports = new LinkedHashMap<>();
      for (String workflow : LinkageInput.childOrder()) {
         String childFlowId = childPrefix + "-" + workflow;
         Map<String, Object> raw = input.child(workflow);
         if (raw == null) {
            missing.add(workflow);
            reports.add(new LinkageProjection.ChildReport(workflow,
               LinkageProjection.CHILD_BLOCKED, childFlowId, null, null, null, null, true, null,
               null, List.of(), List.of(), "missing mandatory " + workflow + " input"));
            continue;
         }
         try {
            AnalysisRequest childRequest = new AnalysisRequest(childFlowId,
               AnalysisKind.fromWire(workflow), raw, input.triggerOrigin(),
               input.formalFailureRef(), request.limits());
            AnalysisResult result = children.analyze(childRequest);
            AnalysisReport report = result.report();
            childReports.put(workflow, report);
            String evidenceRef = childEvidenceRef(workflow, report);
            evidence.add(evidence(evidenceRef, report));
            reports.add(toChildReport(workflow, childFlowId, report, evidenceRef));
         } catch (AnalysisBlockedException e) {
            reports.add(new LinkageProjection.ChildReport(workflow,
               LinkageProjection.CHILD_BLOCKED, e.flowId() == null ? childFlowId : e.flowId(),
               null, null, null, null, true, null, null, List.of(),
               redact(e.blockers()), "the child input gate blocked this analysis"));
         } catch (IllegalArgumentException e) {
            reports.add(new LinkageProjection.ChildReport(workflow,
               LinkageProjection.CHILD_BLOCKED, childFlowId, null, null, null, null, true, null,
               null, List.of(), List.of(redact(message(e))),
               "the child input gate rejected this analysis"));
         } catch (RuntimeException e) {
            reports.add(new LinkageProjection.ChildReport(workflow,
               LinkageProjection.CHILD_FAILED, childFlowId, null, null, null, null, true, null,
               null, List.of(), List.of(redact(message(e))),
               "the child analysis failed unexpectedly"));
         }
      }

      LinkageProjection.PromptBranch prompt = promptBranch(children, input, childPrefix, request.limits());
      missing.clear();
      for (LinkageProjection.ChildReport child : reports) {
         if (!LinkageProjection.CHILD_COMPLETE.equals(child.status())) {
            missing.add(child.workflow());
         }
      }
      boolean complete = missing.isEmpty() && reports.stream()
         .allMatch(child -> LinkageProjection.CHILD_COMPLETE.equals(child.status()));
      AnalysisReport regression = childReports.get("regression");
      String regressionAnalysisId = regression == null ? null : regression.analysisId();
      String regressionDigest = regression == null ? null : regression.reportDigest();
      List<LinkageProjection.ConsistencyFinding> findings = findings(reports);
      LinkageProjection projection = new LinkageProjection(LinkageProjection.SCHEMA,
         LinkageInput.childOrder(), reports, prompt, evidenceRefs(evidence), findings,
         complete ? LinkageProjection.STATUS_COMPLETE : LinkageProjection.STATUS_INCOMPLETE,
         missing, regressionAnalysisId, regressionDigest, null, null);

      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("environment", input.environment());
      inputs.put("version", input.version());
      inputs.put("verificationStatus", complete
         ? AnalysisEnvelope.VERIFICATION_PENDING : AnalysisEnvelope.VERIFICATION_INSUFFICIENT);
      inputs.put("evidenceRefs", evidence);
      inputs.put("libraryMatches", List.of());
      AnalysisRequest prepared = new AnalysisRequest(input.flowId(), AnalysisKind.LINKAGE,
         inputs, input.triggerOrigin(), input.formalFailureRef(), request.limits());
      return new Prepared(prepared, new ProjectionAdapter(projection, prepared.bindingDigest()));
   }

   private static LinkageProjection.ChildReport toChildReport(String workflow, String childFlowId,
                                                              AnalysisReport report,
                                                              String evidenceRef) {
      String status;
      String risk;
      List<String> modules = new ArrayList<>();
      switch (workflow) {
         case "bug" -> {
            BugAnalysisProjection bug = report.bug();
            status = report.hasTenRequiredSections()
               ? LinkageProjection.CHILD_COMPLETE : LinkageProjection.CHILD_INCOMPLETE;
            risk = bug == null ? null : bug.riskLevel();
            if (bug != null) {
               modules.addAll(bug.impactedModules());
            }
         }
         case "log" -> {
            LogProjection log = report.log();
            status = report.hasCompleteSections()
               ? LinkageProjection.CHILD_COMPLETE : LinkageProjection.CHILD_INCOMPLETE;
            risk = log == null ? null : log.riskLevel();
            if (log != null) {
               for (LogProjection.SuspectModule module : log.suspectedModules()) {
                  modules.add(module.module());
               }
            }
         }
         case "sql" -> {
            SqlProjection sql = report.sql();
            status = sql != null && sql.hasEightSections()
               ? LinkageProjection.CHILD_COMPLETE : LinkageProjection.CHILD_INCOMPLETE;
            risk = sql == null ? null : sql.riskLevel();
         }
         case "regression" -> {
            RegressionProjection regression = report.regression();
            status = regression != null && !regression.rows().isEmpty()
               ? LinkageProjection.CHILD_COMPLETE : LinkageProjection.CHILD_INCOMPLETE;
            if (regression != null) {
               Set<String> risks = new LinkedHashSet<>();
               for (RegressionProjection.Row row : regression.rows()) {
                  modules.add(row.module());
                  risks.add(row.risk());
               }
               risk = highestRisk(risks);
            } else {
               risk = null;
            }
         }
         default -> throw new IllegalArgumentException("unknown linkage child: " + workflow);
      }
      return new LinkageProjection.ChildReport(workflow, status, childFlowId,
         report.analysisId(), report.reportDigest(), report.jsonPath(), report.markdownPath(),
         true, evidenceRef, risk, distinct(modules), List.of(), null);
   }

   private static LinkageProjection.PromptBranch promptBranch(AuxiliaryAnalysisService children,
                                                              LinkageInput input,
                                                              String childPrefix,
                                                              io.karatelabs.ext.testflow.core.ArtifactLimits limits) {
      Map<String, Object> prompt = input.prompt();
      if (prompt == null) {
         return null;
      }
      if (!LinkageProjection.PROMPT_PURPOSE.equals(string(prompt.get("purpose")))) {
         return new LinkageProjection.PromptBranch(null, null, "REJECTED", false,
            LinkageProjection.PROMPT_PURPOSE,
            "the optional Prompt branch is only for checking the Bug-analysis prompt");
      }
      // The fifth branch is an analysis child of this exact formal-failure linkage: inherit the
      // linkage envelope's exact environment/version rather than leaving a blank prompt child
      // that its own envelope gate would block. Explicit child values cannot diverge from them.
      Map<String, Object> promptInputs = new LinkedHashMap<>(prompt);
      promptInputs.put("workflowVersion", "1.0");
      promptInputs.put("environment", input.environment());
      promptInputs.put("version", input.version());
      try {
         AnalysisRequest request = new AnalysisRequest(childPrefix + "-prompt",
            AnalysisKind.PROMPT, promptInputs, AnalysisEnvelope.TRIGGER_USER_SUPPLIED, null, limits);
         AnalysisReport report = children.analyze(request).report();
         return new LinkageProjection.PromptBranch(report.analysisId(), report.reportDigest(),
            report.status() == null ? "NOT_RUN" : report.status(), false,
            LinkageProjection.PROMPT_PURPOSE,
            "optional Bug-analysis-prompt check; it cannot change business results or create Bugs");
      } catch (AnalysisBlockedException e) {
         return new LinkageProjection.PromptBranch(null, null, "BLOCKED", false,
            LinkageProjection.PROMPT_PURPOSE, redact(String.join("; ", e.blockers())));
      } catch (RuntimeException e) {
         return new LinkageProjection.PromptBranch(null, null, "BLOCKED", false,
            LinkageProjection.PROMPT_PURPOSE, redact(message(e)));
      }
   }

   private static List<LinkageProjection.ConsistencyFinding> findings(
      List<LinkageProjection.ChildReport> reports) {
      List<LinkageProjection.ConsistencyFinding> findings = new ArrayList<>();
      Map<String, Set<String>> workflowsByModule = new LinkedHashMap<>();
      List<String> allRisks = new ArrayList<>();
      for (LinkageProjection.ChildReport child : reports) {
         for (String module : child.modules()) {
            workflowsByModule.computeIfAbsent(module, key -> new LinkedHashSet<>())
               .add(child.workflow());
         }
         if (child.riskLevel() != null && !allRisks.contains(child.riskLevel())) {
            allRisks.add(child.riskLevel());
         }
      }
      List<String> orderedRisks = new ArrayList<>(List.of("P0", "P1", "P2", "P3"));
      orderedRisks.retainAll(allRisks);
      for (Map.Entry<String, Set<String>> entry : workflowsByModule.entrySet()) {
         if (entry.getValue().size() <= 1) {
            continue;
         }
         List<String> risks = new ArrayList<>();
         List<String> refs = new ArrayList<>();
         for (LinkageProjection.ChildReport child : reports) {
            if (child.modules().contains(entry.getKey())) {
               if (child.riskLevel() != null && !risks.contains(child.riskLevel())) {
                  risks.add(child.riskLevel());
               }
               if (child.evidenceRef() != null && !refs.contains(child.evidenceRef())) {
                  refs.add(child.evidenceRef());
               }
            }
         }
         findings.add(new LinkageProjection.ConsistencyFinding("module.shared",
            "模块「" + entry.getKey() + "」在 " + String.join("、", entry.getValue())
               + " 子报告中作为派生引用出现；不升级为当前证据",
            List.of(entry.getKey()), risks, refs));
      }
      boolean allComplete = reports.size() == LinkageInput.childOrder().size()
         && reports.stream().allMatch(child ->
            LinkageProjection.CHILD_COMPLETE.equals(child.status()));
      boolean everyRisk = reports.stream().allMatch(child -> child.riskLevel() != null);
      if (allRisks.size() > 1) {
         findings.add(new LinkageProjection.ConsistencyFinding("risk.divergent",
            "子报告风险等级为 " + String.join(", ", orderedRisks)
               + "；索引不统一为 P0，需分别人工复核且不产生发布决定",
            List.of(), orderedRisks, evidenceRefsOf(reports)));
      } else if (allRisks.size() == 1 && allComplete && everyRisk) {
         findings.add(new LinkageProjection.ConsistencyFinding("risk.consistent",
            "子报告风险等级均为 " + orderedRisks.get(0)
               + "（派生自各自子报告，不是统一 P0 或发布决定）",
            List.of(), orderedRisks, evidenceRefsOf(reports)));
      } else if (allRisks.size() == 1) {
         findings.add(new LinkageProjection.ConsistencyFinding("risk.incomplete",
            "仅部分子报告给出风险等级（" + orderedRisks.get(0)
               + "），其余子报告未完成或缺少风险证据，不能判定为一致",
            List.of(), orderedRisks, evidenceRefsOf(reports)));
      }
      for (LinkageProjection.ChildReport child : reports) {
         if (LinkageProjection.CHILD_COMPLETE.equals(child.status())) {
            continue;
         }
         findings.add(new LinkageProjection.ConsistencyFinding("child.missing",
            "子工作流 " + child.workflow() + " 未产生完整报告："
               + (child.detail() == null ? child.status() : child.detail()),
            List.of(), List.of(), child.evidenceRef() == null
               ? List.of() : List.of(child.evidenceRef())));
      }
      return List.copyOf(findings);
   }

   private static List<String> evidenceRefsOf(List<LinkageProjection.ChildReport> reports) {
      List<String> refs = new ArrayList<>();
      for (LinkageProjection.ChildReport child : reports) {
         if (child.evidenceRef() != null) {
            refs.add(child.evidenceRef());
         }
      }
      return refs;
   }

   private static String childEvidenceRef(String workflow, AnalysisReport report) {
      return "child-" + workflow + ":" + report.analysisId();
   }

   private static Map<String, Object> evidence(String ref, AnalysisReport report) {
      Map<String, Object> evidence = new LinkedHashMap<>();
      evidence.put("ref", ref);
      evidence.put("origin", "derived");
      evidence.put("sha256", report.reportDigest());
      evidence.put("analysisId", report.analysisId());
      evidence.put("parentEvidenceRefs", List.of("run"));
      return evidence;
   }

   private static List<String> evidenceRefs(List<Map<String, Object>> evidence) {
      List<String> refs = new ArrayList<>();
      for (Map<String, Object> row : evidence) {
         if (row.get("ref") instanceof String ref) {
            refs.add(ref);
         }
      }
      return refs;
   }

   private static String highestRisk(Set<String> risks) {
      for (String risk : List.of("P0", "P1", "P2", "P3")) {
         if (risks.contains(risk)) {
            return risk;
         }
      }
      return null;
   }

   private static List<String> distinct(List<String> values) {
      Set<String> distinct = new LinkedHashSet<>();
      for (String value : values) {
         if (value != null && !value.isBlank()) {
            distinct.add(value);
         }
      }
      return List.copyOf(distinct);
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static String redact(String value) {
      return BugDraftService.redact(value);
   }

   private static List<String> redact(List<String> values) {
      List<String> redacted = new ArrayList<>();
      for (String value : values) {
         redacted.add(redact(value));
      }
      return redacted;
   }

   private static String message(Throwable throwable) {
      String message = throwable == null ? null : throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable == null ? "unknown error" : throwable.getClass().getSimpleName() : message;
   }

   private static final class ProjectionAdapter implements AuxiliaryAnalysisService.Projection {
      private final LinkageProjection projection;
      private final String binding;
      @Override public String requestBinding() { return binding; }

      private ProjectionAdapter(LinkageProjection projection, String binding) {
         this.binding = binding;
         this.projection = projection;
      }

      @Override
      public Map<String, Object> documentFields() {
         Map<String, Object> fields = new LinkedHashMap<>();
         fields.put("linkage", projection.toMap());
         return fields;
      }

      @Override
      public void appendMarkdown(StringBuilder out) {
         out.append(projection.markdown());
      }
   }

   /** The prepared linkage index request plus the typed index projection. */
   public record Prepared(AnalysisRequest request,
                          AuxiliaryAnalysisService.Projection projection) {
   }
}
