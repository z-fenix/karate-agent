package io.karatelabs.ext.testflow.design;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Deterministic, read-only case audit.
 *
 * <p>The service reads cases and approved evidence and writes only {@code case-audit.json/md}. It
 * never edits case IDs, cases, product answers, execution results or bugs. Structural checks are
 * deterministic Java checks; they are reported separately from the live-model semantic evaluation,
 * which is {@code NOT_RUN/EVALUATION_UNAVAILABLE} without a controlled real-model harness.</p>
 */
public final class CaseAuditService {

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final List<String> AUDIT_TOP_LEVEL =
      List.of("schema", "flowId", "auditId", "admission", "digest", "findings",
         "evidenceLimitations", "unresolvedItems", "suggestedRevisions", "semanticEvaluation");

   public CaseAudit audit(AuditRequest request) {
      Objects.requireNonNull(request, "request");
      List<Draft> drafts = new ArrayList<>();
      List<String> limitations = new ArrayList<>();
      LinkedHashSet<String> unresolved = new LinkedHashSet<>();
      DesignEvidence evidence = approvedEvidence(request, drafts, limitations);

      boolean contractValid = true;
      if (evidence != null) {
         contractValid = structuralValidation(request, evidence, drafts);
         if (contractValid) {
            duplicateIntent(request.cases(), drafts);
            testPointLinks(request.cases(), evidence, drafts);
            coverageMinima(request.cases(), evidence, drafts);
            candidateGaps(request.cases(), unresolved);
            conflictAccounting(request.cases(), evidence, drafts);
         }
         semanticUncertainty(evidence, drafts);
      }

      String admission = admission(evidence, contractValid, drafts);
      List<String> suggested = new ArrayList<>();
      for (Draft draft : drafts) {
         if (draft.blocking()) {
            suggested.add(suggestion(draft));
         }
      }
      List<CaseAudit.Finding> findings = assignIds(drafts);
      List<CaseAudit.SuggestedRevision> revisions = suggestedRevisions(findings);
      Map<String, Object> definition = new LinkedHashMap<>();
      definition.put("schema", CaseAudit.SCHEMA);
      definition.put("flowId", request.flowId());
      definition.put("admission", admission);
      definition.put("requirementsDigest", request.requirementsDigest());
      definition.put("evidenceLevel", evidence == null ? request.evidenceLevel()
         : evidence.evidenceLevel());
      definition.put("findings", findings.stream().map(CaseAudit.Finding::toMap).toList());
      definition.put("evidenceLimitations", limitations);
      definition.put("unresolvedItems", List.copyOf(unresolved));
      definition.put("suggestedRevisions", revisions.stream()
         .map(CaseAudit.SuggestedRevision::toMap).toList());
      String digest = Sha256.a(Json.of(definition).toString());
      String auditId = "audit-" + digest.substring(0, 16);
      CaseAudit audit = new CaseAudit(CaseAudit.SCHEMA, request.flowId(), auditId, admission,
         digest, findings, limitations, List.copyOf(unresolved), revisions,
         CaseAudit.SemanticEvaluation.unavailable());

      persist(request.workspace(), audit);
      return audit;
   }

   private DesignEvidence approvedEvidence(AuditRequest request, List<Draft> drafts,
                                           List<String> limitations) {
      try {
         DesignEvidence evidence = DesignEvidence.fromApprovedMap(request.approvedDesignEvidence(),
            request.requirementsDigest());
         if ("L0".equals(evidence.evidenceLevel())) {
            limitations.add("L0: no formal case may be produced and business correctness is not "
               + "proven by rejecting L0");
            drafts.add(Draft.blocking("audit.evidence.insufficient", "",
               "approved evidence is L0; audit must return to clarification",
               "evidenceLevel=L0", "return to clarification; do not treat L0 rejection as proof"));
            return evidence;
         }
         if ("L1".equals(evidence.evidenceLevel())) {
            limitations.add("L1-clear-area-only: only approved clear areas may carry formal cases; "
               + "unresolved areas stay candidate gaps");
         }
         if (!evidence.sourceConflicts().isEmpty()) {
            limitations.add("source-conflicts-present: " + evidence.sourceConflicts().stream()
               .map(DesignEvidence.SourceConflict::id).toList());
         }
         limitations.add("semantic-business-correctness-NOT_RUN");
         return evidence;
      } catch (IllegalArgumentException e) {
         limitations.add("approved-design-evidence-unusable: " + e.getMessage());
         drafts.add(Draft.blocking("audit.evidence.invalid", "",
            "approved design evidence is missing or invalid; no structural check may claim "
               + "business correctness: " + e.getMessage(), "design_evidence",
            "return to clarification and re-approve the requirements evidence"));
         return null;
      }
   }

   private boolean structuralValidation(AuditRequest request, DesignEvidence evidence,
                                        List<Draft> drafts) {
      ObjectNode document = toDocument(request.cases(), request.analysis(), evidence.evidenceLevel());
      List<ValidationIssue> issues = new CanonicalCaseValidator().validate(document);
      for (ValidationIssue issue : issues) {
         drafts.add(Draft.blocking("audit.contract", "",
            issue.code() + (issue.path() == null ? "" : " at " + issue.path()) + ": "
               + issue.message(), issue.code(), "repair the canonical case contract"));
      }
      return issues.isEmpty();
   }

   private void duplicateIntent(List<CanonicalCase> cases, List<Draft> drafts) {
      Map<String, String> firstByIntent = new LinkedHashMap<>();
      for (CanonicalCase value : cases) {
         if (!value.formal()) {
            continue;
         }
         String intent = normalize(value.preconditions()) + "\u0000" + normalize(value.steps())
            + "\u0000" + normalize(value.expectedResult());
         String first = firstByIntent.putIfAbsent(intent, value.caseId());
         if (first != null) {
            drafts.add(Draft.nonBlocking("audit.duplicate.intent", value.caseId(),
               "case duplicates the preconditions/actions/expectation of " + first
                  + "; similar titles alone are not duplicates",
               first, "merge the duplicate while retaining the original ID mapping"));
         }
      }
   }

   private void testPointLinks(List<CanonicalCase> cases, DesignEvidence evidence,
                               List<Draft> drafts) {
      Set<String> known = new LinkedHashSet<>();
      for (DesignEvidence.CoverageRequirement requirement : evidence.coverageRequirements()) {
         known.add(requirement.id());
      }
      for (DesignEvidence.PerformanceTarget target : evidence.performanceTargets()) {
         known.add(target.id());
      }
      Set<String> conflicts = new LinkedHashSet<>();
      for (DesignEvidence.SourceConflict conflict : evidence.sourceConflicts()) {
         conflicts.add(conflict.id());
      }
      for (CanonicalCase value : cases) {
         if (!value.formal()) {
            continue;
         }
         for (String point : value.metadataStrings("testPointIds")) {
            if (conflicts.contains(point)) {
               drafts.add(Draft.blocking("audit.clear-area.violation", value.caseId(),
                  "formal case claims unresolved source conflict " + point
                     + " as a clear area", point,
                  "move the unresolved area to a candidate case with a nonempty gap"));
            } else if (!known.contains(point)) {
               drafts.add(Draft.blocking("audit.test-point.unknown", value.caseId(),
                  "formal case references a test point that is not approved evidence: " + point,
                  point, "link an approved evidence id or keep the area candidate"));
            }
         }
      }
   }

   private void coverageMinima(List<CanonicalCase> cases, DesignEvidence evidence,
                               List<Draft> drafts) {
      for (ValidationIssue issue : new DesignCoverageValidator().validate(evidence, cases)) {
         if (issue.code().startsWith("source.effective-change.conflict")) {
            // Clear-area conflict handling is reported once by testPointLinks.
            continue;
         }
         drafts.add(Draft.blocking("audit.coverage.missing", "",
            issue.code() + ": " + issue.message(), issue.path() == null ? "" : issue.path(),
            "add the missing evidence-backed case or keep the area a candidate gap"));
      }
   }

   private void conflictAccounting(List<CanonicalCase> cases, DesignEvidence evidence,
                                   List<Draft> drafts) {
      Set<String> conflicts = new LinkedHashSet<>();
      for (DesignEvidence.SourceConflict conflict : evidence.sourceConflicts()) {
         conflicts.add(conflict.id());
      }
      for (String conflict : conflicts) {
         boolean candidateGap = cases.stream().anyMatch(value -> value.candidate()
            && !blank(value.gap())
            && value.metadataStrings("testPointIds").contains(conflict));
         if (!candidateGap) {
            drafts.add(Draft.blocking("audit.clear-area.conflict-unaccounted", "",
               "source conflict has no candidate gap disposition: " + conflict, conflict,
               "record the unresolved conflict as a candidate gap"));
         }
      }
   }

   private void semanticUncertainty(DesignEvidence evidence, List<Draft> drafts) {
      drafts.add(Draft.nonBlocking("audit.semantic.clear-area-unverified", "",
         "deterministic structural checks cannot prove business correctness of the approved clear "
            + "area (evidenceLevel=" + evidence.evidenceLevel() + "); rejecting L0 or checking "
            + "structure is not semantic proof",
         "evidenceLevel=" + evidence.evidenceLevel(),
         "a human accepts this uncertainty; live-model semantic evaluation is NOT_RUN"));
   }

   private void candidateGaps(List<CanonicalCase> cases, Set<String> unresolved) {
      for (CanonicalCase value : cases) {
         if (value.candidate()) {
            unresolved.add("candidate-gap:" + value.caseId() + ": " + value.gap());
         }
      }
   }

   private String admission(DesignEvidence evidence, boolean contractValid, List<Draft> drafts) {
      if (evidence == null || "L0".equals(evidence.evidenceLevel())) {
         return CaseAudit.INSUFFICIENT;
      }
      if (!contractValid) {
         return CaseAudit.NOT_ADMISSIBLE;
      }
      boolean blocking = drafts.stream().anyMatch(Draft::blocking);
      return blocking ? CaseAudit.REVISION_ADMISSIBLE : CaseAudit.ADMISSIBLE;
   }

   private String suggestion(Draft draft) {
      return switch (draft.code()) {
         case "audit.evidence.invalid", "audit.evidence.insufficient" -> "return-to-clarification";
         case "audit.clear-area.violation", "audit.clear-area.conflict-unaccounted" ->
            "move-to-candidate-gap";
         case "audit.contract" -> "repair-canonical-contract";
         case "audit.formal.empty" -> "add-formal-case-or-return-to-design";
         default -> "revise-case-or-add-evidence";
      };
   }

   private List<CaseAudit.Finding> assignIds(List<Draft> drafts) {
      List<Draft> sorted = new ArrayList<>(drafts);
      sorted.sort(Comparator.comparing(Draft::code)
         .thenComparing(Draft::caseId)
         .thenComparing(Draft::message));
      List<CaseAudit.Finding> findings = new ArrayList<>();
      int index = 1;
      for (Draft draft : sorted) {
         findings.add(new CaseAudit.Finding(String.format(Locale.ROOT, "AF-%03d", index++),
            draft.caseId(), draft.code(), draft.severity(), draft.message(), draft.evidence(),
            draft.suggestion()));
      }
      return findings;
   }

   private List<CaseAudit.SuggestedRevision> suggestedRevisions(
      List<CaseAudit.Finding> findings) {
      List<CaseAudit.SuggestedRevision> revisions = new ArrayList<>();
      for (CaseAudit.Finding finding : findings) {
         if (finding.blocking()) {
            revisions.add(new CaseAudit.SuggestedRevision(finding.findingId(), finding.caseId(),
               suggestion(new Draft(finding.code(), finding.caseId(), finding.severity(),
                  finding.message(), finding.evidence(), finding.suggestion())),
               finding.suggestion()));
         }
      }
      return revisions;
   }

   private void persist(Workspace workspace, CaseAudit audit) {
      if (workspace == null) {
         return;
      }
      byte[] json = (Json.of(audit.toMap()).toStringPretty() + "\n")
         .getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("design/case-audit.json", json);
      workspace.replaceAtomic("design/case-audit.md",
         audit.markdown().getBytes(StandardCharsets.UTF_8));
   }

   private static ObjectNode toDocument(List<CanonicalCase> cases, Map<String, Object> analysis,
                                        String evidenceLevel) {
      ObjectNode document = MAPPER.createObjectNode();
      document.put("schema", CanonicalCaseValidator.SCHEMA);
      if (evidenceLevel != null && !evidenceLevel.isBlank()) {
         document.put("evidenceLevel", evidenceLevel);
      }
      ArrayNode array = document.putArray("cases");
      for (CanonicalCase value : cases) {
         ObjectNode node = array.addObject();
         node.put("caseId", value.caseId());
         node.put("module", value.module());
         node.put("title", value.title());
         node.put("preconditions", value.preconditions());
         node.put("steps", value.steps());
         node.put("expectedResult", value.expectedResult());
         node.put("priority", value.priority());
         node.put("executionResult", value.executionResult());
         node.put("caseSet", value.caseSet());
         if (value.gap() != null) {
            node.put("gap", value.gap());
         }
         node.set("metadata", MAPPER.valueToTree(value.metadata()));
      }
      if (analysis != null && !analysis.isEmpty()) {
         nodeSet(document, "analysis", analysis);
      }
      return document;
   }

   private static void nodeSet(ObjectNode document, String field, Object value) {
      document.set(field, MAPPER.valueToTree(value));
   }

   private static String normalize(String value) {
      return value == null ? "" : value.replaceAll("\\s+", " ").trim()
         .toLowerCase(Locale.ROOT);
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }

   private record Draft(String code, String caseId, String severity, String message,
                        String evidence, String suggestion) {

      static Draft blocking(String code, String caseId, String message, String evidence,
                            String suggestion) {
         return new Draft(code, caseId, CaseAudit.SEVERITY_BLOCKING, message, evidence, suggestion);
      }

      static Draft nonBlocking(String code, String caseId, String message, String evidence,
                               String suggestion) {
         return new Draft(code, caseId, CaseAudit.SEVERITY_NON_BLOCKING, message, evidence,
            suggestion);
      }

      boolean blocking() {
         return CaseAudit.SEVERITY_BLOCKING.equals(severity);
      }
   }
}
