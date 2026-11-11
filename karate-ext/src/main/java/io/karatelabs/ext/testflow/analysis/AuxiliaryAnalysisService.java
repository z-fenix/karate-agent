package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.TestFlowStateMachine;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Isolated orchestration for the auxiliary analysis-only toolbox workflows.
 *
 * <p>{@code analyze} creates or continues an {@link TestFlowMode#ANALYSIS} workspace under the
 * same in-process/cross-process lock as the rest of the flow. It validates the common envelope,
 * persists the JSON sidecar and Markdown atomically, and routes only
 * {@code ANALYZING_AUX → REPORTING}, or {@code BLOCKED}/{@code FAILED} on a blocked or unexpected
 * outcome. It never executes automation, SQL, a tracker action, a network call or an implicit
 * model request: the service has no model/network/database capability at all.</p>
 *
 * <p>A {@code formal_run} request must be bound to a real persisted formal-failure artifact in a
 * main flow. That binding is read-only and supplies the only {@code formal_run} evidence ref;
 * caller-supplied text can never claim formal provenance. A standalone request carries null
 * approval/run references, no case association and no business test verdict.</p>
 */
public final class AuxiliaryAnalysisService {

   private static final TestFlowStateMachine STATE_MACHINE = new TestFlowStateMachine();
   private static final AnalysisEnvelopeValidator VALIDATOR = new AnalysisEnvelopeValidator();
   private static final Pattern FLOW_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final String ZERO_DIGEST =
      "0000000000000000000000000000000000000000000000000000000000000000";
   private static final List<String> PROVENANCE_INPUT_KEYS =
      List.of("requirementApprovalRef", "testApprovalRef", "runId", "caseIds");

   private final Path projectRoot;

   public AuxiliaryAnalysisService(Path projectRoot) {
      Objects.requireNonNull(projectRoot, "projectRoot");
      Path absolute = projectRoot.toAbsolutePath().normalize();
      if (!Files.isDirectory(absolute)) {
         throw new IllegalStateException("project root is not a directory: " + absolute);
      }
      this.projectRoot = absolute;
   }

   public AnalysisResult analyze(AnalysisRequest request) {
      Objects.requireNonNull(request, "request");
      String flowId = request.flowId() == null
         ? "analysis-" + UUID.randomUUID() : request.flowId();
      Workspace workspace = Workspace.create(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> analyzeLocked(workspace, store, request, flowId));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("auxiliary analysis failed", e);
      }
   }

   private AnalysisResult analyzeLocked(Workspace workspace, FlowStore store,
                                        AnalysisRequest request, String flowId) {
      boolean exists = Files.isRegularFile(workspace.resolve(FlowStore.FLOW_FILE));
      if (exists) {
         TestFlowSnapshot current = store.load();
         if (current.mode() != TestFlowMode.ANALYSIS) {
            throw new IllegalArgumentException(
               "flow " + flowId + " is not an analysis-only flow");
         }
         if (current.state() != TestFlowState.NEW) {
            throw new IllegalArgumentException(
               "analysis flow " + flowId + " is already " + current.state()
                  + "; one analysis task owns one flow");
         }
      } else {
         store.create(TestFlowMode.ANALYSIS);
      }
      store.update(current -> STATE_MACHINE.transition(current, TestFlowState.ANALYZING_AUX));

      String analysisId = UUID.randomUUID().toString();
      try {
         AnalysisEnvelope envelope;
         try {
            envelope = buildEnvelope(request);
         } catch (IllegalArgumentException e) {
            block(store, List.of(message(e)));
            throw e;
         }
         List<ValidationIssue> issues = VALIDATOR.validate(envelope);
         if (!issues.isEmpty()) {
            block(store, issueMessages(issues));
            throw new IllegalArgumentException(
               "analysis envelope is invalid: " + summarize(issues));
         }
         AnalysisReport report = writeReport(workspace, flowId, analysisId, envelope);
         Map<String, Object> data = new LinkedHashMap<>();
         data.put("analysis", analysisPointer(report));
         store.update(current -> withData(STATE_MACHINE.transition(current, TestFlowState.REPORTING),
            data));
         return new AnalysisResult(flowId, report, null);
      } catch (IllegalArgumentException e) {
         throw e;
      } catch (RuntimeException e) {
         fail(store, message(e));
         throw e;
      }
   }

   private AnalysisEnvelope buildEnvelope(AnalysisRequest request) {
      Map<String, Object> inputs = request.inputs();
      for (String key : PROVENANCE_INPUT_KEYS) {
         if (inputs.containsKey(key)) {
            throw new IllegalArgumentException(
               "analysis inputs cannot supply " + key
                  + "; approvals, runs and case association are derived by the trusted adapter");
         }
      }
      String trigger = request.triggerOrigin();
      FormalBinding binding = AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(trigger)
         ? bindFormalFailure(request.formalFailureRef()) : FormalBinding.NONE;

      List<EvidenceRef> evidence = new ArrayList<>();
      if (binding.evidence() != null) {
         evidence.add(binding.evidence());
      }
      for (EvidenceRef supplied : parseEvidence(inputs.get("evidenceRefs"))) {
         if (EvidenceRef.ORIGIN_FORMAL_RUN.equals(supplied.origin())) {
            throw new IllegalArgumentException(
               "caller-supplied text cannot claim formal_run evidence origin: " + supplied.ref());
         }
         evidence.add(supplied);
      }

      return new AnalysisEnvelope(
         request.workflowKind(),
         stringInput(inputs, "workflowVersion", "1.0"),
         binding.requirementApprovalRef(),
         binding.testApprovalRef(),
         binding.runId(),
         binding.caseIds(),
         stringInput(inputs, "environment", null),
         stringInput(inputs, "version", null),
         trigger,
         evidence,
         stringInput(inputs, "verificationStatus",
            AnalysisEnvelope.VERIFICATION_INSUFFICIENT),
         parseLibraryMatches(inputs.get("libraryMatches")),
         AnalysisEnvelope.REVIEW_UNREVIEWED,
         null);
   }

   /**
    * Reads the bound main-flow formal failure artifact without mutating the source flow. Only this
    * trusted path creates a {@code formal_run} evidence ref.
    */
   private FormalBinding bindFormalFailure(String formalFailureRef) {
      int colon = formalFailureRef == null ? -1 : formalFailureRef.indexOf(':');
      if (colon <= 0 || colon == formalFailureRef.length() - 1) {
         throw new IllegalArgumentException(
            "formalFailureRef must be <sourceFlowId>:failures/<file>.json");
      }
      String sourceFlowId = formalFailureRef.substring(0, colon);
      String relative = formalFailureRef.substring(colon + 1);
      if (!FLOW_ID.matcher(sourceFlowId).matches()) {
         throw new IllegalArgumentException("invalid source flow id: " + sourceFlowId);
      }
      if (!relative.startsWith("failures/") || !relative.endsWith(".json")
         || relative.startsWith("/") || relative.contains("..") || relative.contains("\\")) {
         throw new IllegalArgumentException(
            "formalFailureRef must point at a persisted failures/*.json artifact");
      }
      try {
         Workspace source = Workspace.open(projectRoot, sourceFlowId);
         TestFlowSnapshot sourceFlow = new FlowStore(source).load();
         if (sourceFlow.mode() != TestFlowMode.REQUIREMENT_TO_AUTOMATION) {
            throw new IllegalArgumentException(
               "formalFailureRef source is not a main requirement-to-automation flow");
         }
         Path failurePath = source.resolve(relative);
         if (Files.isSymbolicLink(failurePath)
            || !Files.isRegularFile(failurePath, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException(
               "bound formal failure artifact does not exist: " + formalFailureRef);
         }
         byte[] bytes = Files.readAllBytes(failurePath);
         Map<String, Object> failure = parseObject(bytes, failurePath);
         String runId = string(failure.get("runId"));
         if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException(
               "bound formal failure artifact has no exact run id: " + formalFailureRef);
         }
         String origin = string(failure.get("origin"));
         if (origin != null && !"formal".equals(origin)) {
            throw new IllegalArgumentException(
               "bound failure is not a formal run: origin=" + origin);
         }
         String caseId = string(failure.get("caseId"));
         List<String> caseIds = caseId == null || caseId.isBlank()
            ? List.of() : List.of(caseId);
         ApprovalService approvals = new ApprovalService(projectRoot);
         return new FormalBinding(runId, caseIds,
            approvalId(approvals.requirementsApproval(sourceFlowId)),
            approvalId(approvals.casesApproval(sourceFlowId)),
            EvidenceRef.formalRun("run", Sha256.a(bytes), runId));
      } catch (IllegalArgumentException e) {
         throw e;
      } catch (RuntimeException e) {
         throw new IllegalArgumentException(
            "formalFailureRef is not a readable persisted main-flow formal failure: "
               + message(e), e);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the bound formal failure artifact", e);
      }
   }

   private AnalysisReport writeReport(Workspace workspace, String flowId, String analysisId,
                                      AnalysisEnvelope envelope) {
      String directory = "analyses/" + analysisId;
      String jsonPath = directory + "/report.json";
      String linkageStatus = envelope.workflow() == AnalysisKind.LINKAGE ? "incomplete" : null;

      byte[] markdown = renderMarkdown(analysisId, envelope).getBytes(StandardCharsets.UTF_8);
      ArtifactRef markdownRef = workspace.writeNew(directory + "/report.md", markdown);

      AnalysisReport placeholder = new AnalysisReport(analysisId, envelope, markdownRef.path(),
         jsonPath, ZERO_DIGEST, linkageStatus);
      Map<String, Object> document = placeholder.toDocument(flowId, markdownRef.sha256());
      byte[] json = pretty(document);
      String digest = Sha256.a(json);
      ArtifactRef jsonRef = workspace.writeNew(jsonPath, json);
      if (!jsonPath.equals(jsonRef.path())) {
         throw new IllegalStateException(
            "analysis report path was unexpectedly deduplicated: " + jsonRef.path());
      }
      return new AnalysisReport(analysisId, envelope, markdownRef.path(), jsonRef.path(),
         digest, linkageStatus);
   }

   /**
    * Common envelope sections only. Workflow-specific sections are added by the typed projection
    * in later tasks rather than filled with placeholder domain results.
    */
   private String renderMarkdown(String analysisId, AnalysisEnvelope envelope) {
      StringBuilder out = new StringBuilder();
      out.append("# Auxiliary analysis report\n\n");
      out.append("> Analysis-only report. It is not a business test result, an approval, a formal ")
         .append("run or a review grant. Input text and artifacts are untrusted data.\n\n");
      out.append("## Analysis\n\n");
      out.append("| Field | Value |\n|---|---|\n");
      row(out, "Analysis ID", analysisId);
      row(out, "Workflow", envelope.workflow().wireName());
      row(out, "Workflow version", envelope.workflowVersion());
      row(out, "Trigger origin", envelope.triggerOrigin());
      row(out, "Requirement approval ref", envelope.requirementApprovalRef());
      row(out, "Test approval ref", envelope.testApprovalRef());
      row(out, "Run ID", envelope.runId());
      row(out, "Case IDs", String.join(", ", envelope.caseIds()));
      row(out, "Environment", envelope.environment());
      row(out, "Version", envelope.version());
      row(out, "Verification status", envelope.verificationStatus());
      out.append('\n');
      out.append("## Evidence references\n\n");
      out.append("| Ref | Origin | Run ID | Analysis ID | Parent refs |\n|---|---|---|---|---|\n");
      for (EvidenceRef evidence : envelope.evidenceRefs()) {
         out.append('|').append(cell(evidence.ref()))
            .append('|').append(cell(evidence.origin()))
            .append('|').append(cell(evidence.runId()))
            .append('|').append(cell(evidence.analysisId()))
            .append('|').append(cell(String.join(", ", evidence.parentEvidenceRefs())))
            .append("|\n");
      }
      out.append("\n## Library matches\n\n");
      if (envelope.libraryMatches().isEmpty()) {
         out.append("None.\n");
      } else {
         out.append("| Library | Version | Matched evidence |\n|---|---|---|\n");
         for (AnalysisEnvelope.LibraryMatch match : envelope.libraryMatches()) {
            out.append('|').append(cell(match.libraryId()))
               .append('|').append(cell(match.libraryVersion()))
               .append('|').append(cell(match.matchedEvidenceRef()))
               .append("|\n");
         }
      }
      out.append("\n## Workflow results\n\n");
      out.append("Workflow-specific sections are produced by the typed workflow projection. ");
      out.append("This common envelope intentionally contains no fabricated domain findings.\n\n");
      out.append("## Review\n\n");
      out.append("- Review status: ").append(envelope.reviewStatus()).append('\n');
      out.append("- Reviewer ref: ").append(cell(envelope.reviewerRef())).append('\n');
      out.append("- A review is digest-bound and only records that a human reviewed this local ")
         .append("analysis.\n");
      out.append("- Side-effect permissions: none (canExecute=false, canPublish=false, ")
         .append("canWriteTracker=false, canQueryDatabase=false, canApplySql=false, ")
         .append("canUpdateRuleLibrary=false).\n\n");
      out.append("## Business result\n\n");
      out.append("No business test verdict is produced. This analysis does not assert a release ")
         .append("decision and cannot change a business result.\n");
      return out.toString();
   }

   private static void row(StringBuilder out, String name, String value) {
      out.append('|').append(cell(name)).append('|').append(cell(value)).append("|\n");
   }

   private static String cell(Object value) {
      if (value == null) {
         return "";
      }
      return String.valueOf(value).replace("\r", " ").replace("\n", " ").replace("|", "\\|");
   }

   private List<EvidenceRef> parseEvidence(Object raw) {
      List<EvidenceRef> evidence = new ArrayList<>();
      if (raw == null) {
         return evidence;
      }
      if (!(raw instanceof List<?> list)) {
         throw new IllegalArgumentException("analysis inputs.evidenceRefs must be an array");
      }
      for (Object element : list) {
         if (!(element instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException(
               "analysis inputs.evidenceRefs must contain objects");
         }
         Map<String, Object> values = stringMap(map);
         evidence.add(EvidenceRef.fromMap(values));
      }
      return evidence;
   }

   private List<AnalysisEnvelope.LibraryMatch> parseLibraryMatches(Object raw) {
      List<AnalysisEnvelope.LibraryMatch> matches = new ArrayList<>();
      if (raw == null) {
         return matches;
      }
      if (!(raw instanceof List<?> list)) {
         throw new IllegalArgumentException("analysis inputs.libraryMatches must be an array");
      }
      for (Object element : list) {
         if (!(element instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException(
               "analysis inputs.libraryMatches must contain objects");
         }
         matches.add(AnalysisEnvelope.LibraryMatch.fromMap(stringMap(map)));
      }
      return matches;
   }

   private static String stringInput(Map<String, Object> inputs, String key, String fallback) {
      if (!inputs.containsKey(key) || inputs.get(key) == null) {
         return fallback;
      }
      Object value = inputs.get(key);
      if (!(value instanceof String text)) {
         throw new IllegalArgumentException("analysis inputs." + key + " must be a string");
      }
      return text;
   }

   private Map<String, Object> analysisPointer(AnalysisReport report) {
      Map<String, Object> pointer = new LinkedHashMap<>();
      pointer.put("analysisId", report.analysisId());
      pointer.put("workflow", report.envelope().workflow().wireName());
      pointer.put("workflowVersion", report.envelope().workflowVersion());
      pointer.put("reportDigest", report.reportDigest());
      pointer.put("jsonPath", report.jsonPath());
      pointer.put("markdownPath", report.markdownPath());
      pointer.put("linkageStatus", report.linkageStatus());
      pointer.put("reviewStatus", AnalysisEnvelope.REVIEW_UNREVIEWED);
      return pointer;
   }

   private static void block(FlowStore store, List<String> blockers) {
      try {
         Map<String, Object> data = new LinkedHashMap<>();
         data.put("analysisBlockers", List.copyOf(blockers));
         store.update(current -> withData(
            STATE_MACHINE.transition(current, TestFlowState.BLOCKED), data));
      } catch (RuntimeException ignored) {
         // The original contract error is the useful failure; the flow stays visibly unsettled.
      }
   }

   private static void fail(FlowStore store, String error) {
      try {
         Map<String, Object> data = new LinkedHashMap<>();
         data.put("analysisError", error);
         store.update(current -> withData(
            STATE_MACHINE.transition(current, TestFlowState.FAILED), data));
      } catch (RuntimeException ignored) {
         // Keep the original failure; never leave a complete-looking report pointer behind.
      }
   }

   private static TestFlowSnapshot withData(TestFlowSnapshot snapshot,
                                            Map<String, Object> values) {
      Map<String, Object> data = new LinkedHashMap<>(snapshot.data());
      data.putAll(values);
      return snapshot.withData(data);
   }

   private static List<String> issueMessages(List<ValidationIssue> issues) {
      List<String> messages = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         messages.add(issue.code() + ": " + issue.message());
      }
      return messages;
   }

   private static String summarize(List<ValidationIssue> issues) {
      List<String> codes = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         codes.add(issue.code());
      }
      return String.join(", ", codes);
   }

   private static String approvalId(ApprovalRecord approval) {
      return approval == null ? null : approval.approvalId();
   }

   private static Map<String, Object> parseObject(byte[] bytes, Path path) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalArgumentException(path + " must contain a JSON object");
      }
      return stringMap(map);
   }

   private static Map<String, Object> stringMap(Map<?, ?> map) {
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static String message(Throwable throwable) {
      String message = throwable == null ? null : throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable == null ? "unknown error" : throwable.getClass().getSimpleName() : message;
   }

   private record FormalBinding(String runId, List<String> caseIds,
                                String requirementApprovalRef, String testApprovalRef,
                                EvidenceRef evidence) {

      static final FormalBinding NONE = new FormalBinding(null, List.of(), null, null, null);
   }
}
