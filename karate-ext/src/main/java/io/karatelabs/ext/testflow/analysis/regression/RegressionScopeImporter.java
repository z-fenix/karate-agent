package io.karatelabs.ext.testflow.analysis.regression;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.analysis.AnalysisKind;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisReviewService;
import io.karatelabs.ext.testflow.analysis.AnalysisReviewStaleException;
import io.karatelabs.ext.testflow.analysis.linkage.LinkageProjection;
import io.karatelabs.ext.testflow.core.ApprovalDigest;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.IllegalTransitionException;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.TestFlowStateMachine;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import io.karatelabs.ext.testflow.design.CaseMerger;
import io.karatelabs.ext.testflow.design.CaseRevisionService;
import io.karatelabs.ext.testflow.design.DesignBinding;
import io.karatelabs.ext.testflow.design.MergeResult;
import io.karatelabs.ext.testflow.design.MergeSupplement;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Digest-bound import of one standalone regression analysis into an existing main flow.
 *
 * <p>The main flow must carry an explicit association created at Intake/R for the exact
 * {@code analysisId}, {@code reportDigest} and change digest, and the current R approval must
 * still match that association. Import happens only after initial Design: it recomputes the scope
 * against the current canonical cases, merges new suggestions as candidate cases, writes the
 * {@code design/regression-scope} sidecars and returns to {@code AUDITING}. A changed/new scope
 * invalidates T and never starts authoring, automation or a formal run.</p>
 */
public final class RegressionScopeImporter {

   public static final String ASSOCIATION_KEY = "regressionAnalysis";
   public static final String ASSOCIATION_SCHEMA =
      "karate-test-flow-regression-link/v1";
   public static final String SCOPE_DATA_KEY = "regressionScope";
   public static final String SCOPE_STATE_SCHEMA = RegressionProjection.SCHEMA;
   public static final String SCOPE_JSON = "design/regression-scope.json";
   public static final String SCOPE_MARKDOWN = "design/regression-scope.md";
   public static final String PENDING_JSON = "design/regression-import.pending.json";
   public static final String PENDING_SCHEMA =
      "karate-test-flow-regression-import-pending/v1";

   /**
    * Package-private crash-injection seam used only by deterministic recovery tests. Production
    * code leaves it null. It runs after the pending marker is durably written and before the
    * canonical/binding artifacts are committed, so a test can model a crash at that exact point.
    */
   static volatile Runnable afterPendingWrite;

   private static final String CANONICAL_CASES = "design/canonical-cases.json";
   private static final TestFlowStateMachine STATE_MACHINE = new TestFlowStateMachine();
   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final Pattern FLOW_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern ANALYSIS_ID =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
   private static final Set<TestFlowState> PRE_DESIGN = Set.of(
      TestFlowState.NEW, TestFlowState.INTAKING, TestFlowState.CLARIFYING,
      TestFlowState.AWAITING_REQUIREMENTS_APPROVAL, TestFlowState.DESIGNING);
   private static final Set<TestFlowState> PRE_R = Set.of(
      TestFlowState.NEW, TestFlowState.INTAKING, TestFlowState.CLARIFYING,
      TestFlowState.AWAITING_REQUIREMENTS_APPROVAL);
   private static final Set<String> INTERNAL_ACTORS = Set.of(
      "stage", "model", "llm", "agent", "system", "document", "flow");
   private static final Set<String> INTERNAL_ORIGINS = Set.of(
      "stage", "model", "llm", "agent", "system", "document", "flow");
   private static final Pattern ORIGIN = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{1,31}");

   private final Path projectRoot;
   private final ApprovalService approvals;
   private final AnalysisReviewService reviews;

   public RegressionScopeImporter(Path projectRoot) {
      Objects.requireNonNull(projectRoot, "projectRoot");
      Path absolute = projectRoot.toAbsolutePath().normalize();
      this.projectRoot = absolute;
      this.approvals = new ApprovalService(absolute);
      this.reviews = new AnalysisReviewService(absolute);
   }

   public RegressionImport importIntoMain(String flowId, String analysisId,
                                          String reportDigest) {
      validate(flowId, FLOW_ID, "flowId");
      validate(analysisId, ANALYSIS_ID, "analysisId");
      validate(reportDigest, DIGEST, "reportDigest");
      Workspace workspace = Workspace.open(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> importLocked(workspace, store, flowId, analysisId,
            reportDigest));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("regression scope import failed", e);
      }
   }

   /** Records the exact analysis reference at the current R gate; not an approval/execution. */
   public RegressionLink linkIntoMain(String flowId, String analysisId, String reportDigest,
                                      String actor, String origin)
      throws ApprovalRequiredException {
      validate(flowId, FLOW_ID, "flowId");
      validate(analysisId, ANALYSIS_ID, "analysisId");
      validate(reportDigest, DIGEST, "reportDigest");
      validateAuthority(actor, origin);
      Workspace workspace = Workspace.open(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> linkLocked(workspace, store, flowId, analysisId,
            reportDigest, actor, origin));
      } catch (ApprovalRequiredException e) {
         throw e;
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("regression scope link failed", e);
      }
   }

   private RegressionLink linkLocked(Workspace workspace, FlowStore store, String flowId,
                                     String analysisId, String reportDigest,
                                     String actor, String origin)
      throws ApprovalRequiredException {
      TestFlowSnapshot flow = store.load();
      if (flow.mode() != TestFlowMode.REQUIREMENT_TO_AUTOMATION) {
         throw new IllegalStateException(
            "regression analysis can only be linked to a main requirement-to-automation flow");
      }
      if (PRE_R.contains(flow.state())) {
         throw new ApprovalRequiredException(
            "regression analysis must be linked at or after the R gate, not "
               + flow.state().name());
      }
      if (flow.state().isTerminal() || flow.state() == TestFlowState.BLOCKED) {
         throw new IllegalStateException(
            "a " + flow.state().name() + " flow cannot receive a regression analysis link");
      }
      ApprovalRecord requirements;
      try {
         requirements = currentRequirements(workspace);
      } catch (IllegalStateException e) {
         throw new ApprovalRequiredException(e.getMessage(), e);
      }
      requireSettledAnalysisFlow(analysisId);
      ScopeSource source = scopeSource(analysisId, reportDigest);
      RegressionProjection projection = source.projection();
      if (projection == null || projection.rows().isEmpty()) {
         throw new IllegalStateException(
            "an insufficient regression analysis cannot be linked as main-flow scope");
      }
      String linkedAt = Instant.now().toString();
      Map<String, Object> association = new LinkedHashMap<>();
      association.put("schema", ASSOCIATION_SCHEMA);
      association.put(ASSOCIATION_KEY, true);
      association.put("analysisId", analysisId);
      association.put("reportDigest", source.carrier().reportDigest());
      association.put("regressionAnalysisId", source.regressionAnalysisId());
      association.put("regressionDigest", source.regressionDigest());
      association.put("changeDigest", projection.changeDigest());
      association.put("requirementsApprovalId", requirements.approvalId());
      association.put("requirementsDigest", requirements.digest());
      association.put("analysisJsonPath", source.carrier().jsonPath());
      association.put("analysisMarkdownPath", source.carrier().markdownPath());
      association.put("analysisMarkdownSha256", source.carrier().markdownSha256());
      association.put("reviewStatus", source.carrier().review().reviewStatus());
      association.put("linkedAt", linkedAt);
      Map<String, Object> linkedBy = new LinkedHashMap<>();
      linkedBy.put("actor", actor);
      linkedBy.put("origin", origin);
      association.put("linkedBy", linkedBy);
      association.put("linkStatus", "linked");
      store.update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         data.put(ASSOCIATION_KEY, association);
         return current.withData(data);
      });
      return new RegressionLink(flowId, analysisId, source.carrier().reportDigest(),
         projection.changeDigest(), requirements.approvalId(), requirements.digest(),
         source.carrier().jsonPath(), source.carrier().markdownPath(),
         source.carrier().markdownSha256(),
         source.carrier().review().reviewStatus(), linkedAt, actor, origin);
   }

   /**
    * Resolves the exact regression report to import. A standalone regression analysis is used
    * directly. A linkage index is only a reference: the independently committed regression child
    * report named by the index is verified and used, so the index can never upgrade evidence or
    * substitute an aggregate narrative. The caller may bind either the linkage carrier digest or
    * the exact child digest; the actual imported scope is always the child.
    */
   private ScopeSource scopeSource(String analysisId, String reportDigest) {
      requireSettledAnalysisFlow(analysisId);
      AnalysisReviewService.CommittedAnalysis carrier = reviews.committed(analysisId);
      AnalysisReport report = carrier.report();
      if (report.envelope().workflow() == AnalysisKind.REGRESSION) {
         if (!reportDigest.equals(carrier.reportDigest())) {
            throw new AnalysisReviewStaleException(analysisId,
               "the expected report digest does not match the committed regression report");
         }
         return new ScopeSource(carrier, carrier, analysisId, carrier.reportDigest(),
            requireProjection(report));
      }
      if (report.envelope().workflow() == AnalysisKind.LINKAGE) {
         LinkageProjection linkage = report.linkage();
         if (linkage == null) {
            throw new IllegalStateException(
               "the linkage analysis has no typed linkage index");
         }
         if (!reportDigest.equals(carrier.reportDigest())
            && !reportDigest.equals(linkage.regressionDigest())) {
            throw new AnalysisReviewStaleException(analysisId,
               "the expected digest does not match the linkage index or its regression child");
         }
         String childId = linkage.regressionAnalysisId();
         String childDigest = linkage.regressionDigest();
         if (childId == null || childDigest == null) {
            throw new IllegalStateException(
               "the linkage index does not carry a committed regression child report");
         }
         LinkageProjection.ChildReport regressionChild = null;
         for (LinkageProjection.ChildReport child : linkage.childReports()) {
            if (child != null && "regression".equals(child.workflow())) {
               regressionChild = child;
               break;
            }
         }
         if (regressionChild == null
            || !LinkageProjection.CHILD_COMPLETE.equals(regressionChild.status())) {
            throw new IllegalStateException(
               "the linkage regression child is not COMPLETE; it cannot provide importable scope");
         }
         if (!childId.equals(regressionChild.analysisId())
            || !childDigest.equals(regressionChild.reportDigest())) {
            throw new IllegalStateException(
               "the linkage regression identity does not match its child report reference");
         }
         requireSettledAnalysisFlow(childId);
         AnalysisReviewService.CommittedAnalysis child =
            committed(childId, childDigest);
         if (child.report().envelope().workflow() != AnalysisKind.REGRESSION) {
            throw new IllegalStateException(
               "the linkage regression reference is not a standalone regression report");
         }
         return new ScopeSource(carrier, child, childId, childDigest,
            requireProjection(child.report()));
      }
      throw new IllegalStateException(
         "only a standalone regression analysis or a linkage index carrying one can be linked or "
            + "imported, not " + report.envelope().workflow().wireName());
   }

   private static RegressionProjection requireProjection(AnalysisReport report) {
      RegressionProjection projection = report.regression();
      if (projection == null) {
         throw new IllegalStateException(
            "the regression analysis report has no typed regression projection");
      }
      return projection;
   }

   private AnalysisReviewService.CommittedAnalysis committed(String analysisId,
                                                             String reportDigest) {
      try {
         return reviews.committed(analysisId, reportDigest);
      } catch (AnalysisReviewStaleException e) {
         throw e;
      } catch (RuntimeException e) {
         throw new IllegalStateException(
            "the analysis report is not a committed analysis-only report: " + e.getMessage(), e);
      }
   }

   private static void validateAuthority(String actor, String origin) {
      if (actor == null || actor.isBlank()) {
         throw new IllegalArgumentException("an external link actor is required");
      }
      if (INTERNAL_ACTORS.contains(actor.trim().toLowerCase(Locale.ROOT))) {
         throw new IllegalArgumentException(
            "stage/model text cannot act as an external link actor: " + actor);
      }
      if (origin == null || !ORIGIN.matcher(origin).matches()) {
         throw new IllegalArgumentException("an external link origin is required");
      }
      if (INTERNAL_ORIGINS.contains(origin.toLowerCase(Locale.ROOT))) {
         throw new IllegalArgumentException(
            "stage/model sources cannot act as an external link origin: " + origin);
      }
   }

   private RegressionImport importLocked(Workspace workspace, FlowStore store, String flowId,
                                         String analysisId, String reportDigest) {
      TestFlowSnapshot flow = store.load();
      if (flow.mode() != TestFlowMode.REQUIREMENT_TO_AUTOMATION) {
         throw new IllegalStateException(
            "regression scope can only be imported into a main requirement-to-automation flow");
      }
      if (flow.state().isTerminal()) {
         throw new IllegalStateException(
            "a " + flow.state().name() + " flow cannot receive a regression scope");
      }
      ScopeSource source = scopeSource(analysisId, reportDigest);
      RegressionProjection projection = source.projection();
      if (projection == null) {
         throw new IllegalStateException(
            "the analysis report has no typed regression projection");
      }
      if (projection.rows().isEmpty()) {
         throw new IllegalStateException(
            "the regression analysis has no substantive rows; insufficient evidence cannot be "
               + "imported as scope");
      }
      ApprovalRecord requirements = currentRequirements(workspace);
      verifyAssociation(flow, analysisId, reportDigest, projection, requirements, source);
      DesignCheck design = verifyInitialDesign(workspace, flow, requirements, analysisId,
         reportDigest);
      DesignBinding currentBinding = design.binding();
      boolean recovering = design.recovering();
      TestFlowState target = auditingState(flow);

      Rescope rescope = recompute(workspace, projection, flow.data());
      boolean canonicalWrite = rescope.canonicalChanged() || recovering;
      DesignBinding binding = currentBinding;
      if (canonicalWrite && !(recovering && design.durableNew()
            && !rescope.canonicalChanged())) {
         byte[] canonical = rescope.canonicalBytes();
         binding = DesignBinding.create(workspace, requirements,
            "regression-" + UUID.randomUUID(), canonical);
      }
      // On a fresh attempt the old digest is the binding actually read. On recovery it is the
      // original old binding digest preserved in the pending marker, never the now-new canonical.
      String oldCanonicalSha = recovering
         ? design.originalOldCanonicalSha() : currentBinding.canonicalSha256();
      Map<String, Object> pending = pendingMarker(analysisId, reportDigest, requirements,
         oldCanonicalSha, Sha256.a(rescope.canonicalBytes()));
      workspace.replaceAtomic(PENDING_JSON, pretty(pending));
      Runnable crash = afterPendingWrite;
      if (crash != null) {
         crash.run();
      }
      if (rescope.canonicalChanged()) {
         workspace.replaceAtomic(CANONICAL_CASES, rescope.canonicalBytes());
      }
      if (canonicalWrite) {
         binding.write(workspace);
      }
      Map<String, Object> scopeData = scopeData(flowId, source, requirements, rescope);
      workspace.replaceAtomic(SCOPE_JSON, pretty(scopeData));
      workspace.replaceAtomic(SCOPE_MARKDOWN,
         scopeMarkdown(source, projection, rescope).getBytes(StandardCharsets.UTF_8));

      boolean hadCaseApproval = flow.data().containsKey("casesApproval");
      boolean invalidateCaseApproval = hadCaseApproval
         && (rescope.scopeChanged() || rescope.canonicalChanged() || recovering);
      DesignBinding writtenBinding = binding;
      store.update(current -> {
         TestFlowSnapshot next = current.state() == target
            ? current : transitionToAuditing(current);
         Map<String, Object> data = new LinkedHashMap<>(next.data());
         data.put(SCOPE_DATA_KEY, scopeData);
         if (canonicalWrite) {
            data.put("designBinding", writtenBinding.toMap());
         }
         if (rescope.scopeChanged() || rescope.canonicalChanged() || recovering) {
            data.remove("designAudit");
            data.remove("designExport");
            Map<String, Object> invalidated = new LinkedHashMap<>();
            invalidated.put("reason", "regression-scope-changed");
            invalidated.put("analysisId", analysisId);
            invalidated.put("reportDigest", reportDigest);
            data.put("designAuditInvalidated", invalidated);
         }
         if (invalidateCaseApproval) {
            data.remove("casesApproval");
            Map<String, Object> marker = new LinkedHashMap<>();
            marker.put("reason", "regression-scope-changed");
            marker.put("analysisId", analysisId);
            marker.put("reportDigest", reportDigest);
            data.put("casesApprovalInvalidated", marker);
         }
         return next.withData(data);
      });
      try {
         Files.deleteIfExists(workspace.resolve(PENDING_JSON));
      } catch (IOException ignored) {
         // An undeleted marker is safe: a retry verifies it and completes idempotently.
      }

      return new RegressionImport(flowId, analysisId, reportDigest,
         rescope.scopeDigest(), projection.changeDigest(), rescope.mergedCaseIds(),
         rescope.addedCaseIds(), rescope.scopeChanged(), invalidateCaseApproval,
         TestFlowState.AUDITING.name(), true, true, false, null);
   }

   private Workspace requireSettledAnalysisFlow(String analysisId) {
      Workspace analysis;
      try {
         analysis = AnalysisReviewService.workspaceFor(projectRoot, analysisId);
      } catch (RuntimeException e) {
         throw new IllegalStateException(
            "the analysis report is missing or is not a committed analysis-only report: "
               + e.getMessage(), e);
      }
      TestFlowSnapshot analysisFlow = new FlowStore(analysis).load();
      if (analysisFlow.mode() != TestFlowMode.ANALYSIS) {
         throw new IllegalStateException(
            "the analysis id does not belong to an analysis-only flow");
      }
      if (analysisFlow.state() != TestFlowState.REPORTING
         && analysisFlow.state() != TestFlowState.COMPLETED) {
         throw new IllegalStateException(
            "the analysis flow has no settled report: " + analysisFlow.state());
      }
      return analysis;
   }

   private ApprovalRecord currentRequirements(Workspace workspace) {
      ApprovalRecord approval = approvals.requirementsApproval(workspace.flowId());
      if (approval == null) {
         throw new IllegalStateException(
            "the main flow has no requirements approval; the change is not confirmed at R");
      }
      String current;
      try {
         current = approvals.currentRequirementsDigestReadOnly(workspace);
      } catch (RuntimeException e) {
         throw new IllegalStateException(
            "the current requirements definition cannot be verified at R: "
               + e.getMessage(), e);
      }
      if (!approval.digest().equals(current)) {
         throw new IllegalStateException(
            "the requirements approval is stale; the change is not confirmed at the current R");
      }
      verifySnapshot(workspace, approval);
      return approval;
   }

   private void verifySnapshot(Workspace workspace, ApprovalRecord approval) {
      Path path = workspace.resolve(approval.snapshot().path());
      if (Files.isSymbolicLink(path)
         || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw new IllegalStateException("the current requirements approval snapshot is missing");
      }
      byte[] bytes = read(path);
      if (!approval.snapshot().sha256().equals(Sha256.a(bytes))
         || approval.snapshot().size() != bytes.length) {
         throw new IllegalStateException(
            "the current requirements approval snapshot bytes changed");
      }
      Map<String, Object> snapshot = parseObject(bytes);
      if (!ApprovalDigest.COMPLETED_SCHEMA.equals(string(snapshot.get("schema")))
         || !approval.kind().equals(string(snapshot.get("kind")))
         || !approval.digest().equals(string(snapshot.get("digest")))) {
         throw new IllegalStateException(
            "the current requirements approval snapshot identity is stale");
      }
   }

   private void verifyAssociation(TestFlowSnapshot flow, String analysisId,
                                  String reportDigest, RegressionProjection projection,
                                  ApprovalRecord requirements, ScopeSource source) {
      Map<String, Object> association = map(flow.data().get(ASSOCIATION_KEY));
      if (association.isEmpty()) {
         throw new IllegalStateException(
            "the main flow has no verified regression analysis association");
      }
      if (!analysisId.equals(string(association.get("analysisId")))) {
         throw new IllegalStateException(
            "the analysis id does not match the main-flow regression association");
      }
      boolean digestMatch = reportDigest.equals(string(association.get("reportDigest")))
         || reportDigest.equals(string(association.get("regressionDigest")));
      if (!digestMatch) {
         throw new IllegalStateException(
            "the report digest does not match the main-flow regression association");
      }
      String linkedChildId = string(association.get("regressionAnalysisId"));
      if (linkedChildId == null) {
         linkedChildId = analysisId;
      }
      String linkedChildDigest = string(association.get("regressionDigest"));
      if (linkedChildDigest == null) {
         linkedChildDigest = string(association.get("reportDigest"));
      }
      if (!source.regressionAnalysisId().equals(linkedChildId)
         || !source.regressionDigest().equals(linkedChildDigest)) {
         throw new IllegalStateException(
            "the independently committed regression child does not match the main-flow "
               + "association");
      }
      if (!projection.changeDigest().equals(string(association.get("changeDigest")))) {
         throw new IllegalStateException(
            "the regression change digest does not match the main-flow association");
      }
      if (!requirements.approvalId().equals(
            string(association.get("requirementsApprovalId")))
         || !requirements.digest().equals(string(association.get("requirementsDigest")))) {
         throw new IllegalStateException(
            "the regression analysis is not confirmed by the current R approval");
      }
   }

   /**
    * The exact regression source. For linkage the carrier index only references the independently
    * committed regression child, which is the report the scope is actually derived from.
    */
   private record ScopeSource(AnalysisReviewService.CommittedAnalysis carrier,
                              AnalysisReviewService.CommittedAnalysis regression,
                              String regressionAnalysisId,
                              String regressionDigest,
                              RegressionProjection projection) {
   }

   private DesignCheck verifyInitialDesign(Workspace workspace, TestFlowSnapshot flow,
                                           ApprovalRecord requirements, String analysisId,
                                           String reportDigest) {
      if (PRE_DESIGN.contains(flow.state())) {
         throw new IllegalStateException(
            "regression scope is imported after initial Design; the flow is " + flow.state());
      }
      if (!DesignBinding.exists(workspace)) {
         throw new IllegalStateException(
            "initial Design is not complete: the durable design binding is missing");
      }
      DesignBinding binding = DesignBinding.read(workspace);
      if (!workspace.flowId().equals(binding.flowId()) || !binding.matches(requirements)) {
         throw new IllegalStateException(
            "the current design binding does not belong to the current R approval");
      }
      byte[] canonical = read(workspace.resolve(CANONICAL_CASES));
      String canonicalSha = Sha256.a(canonical);
      Pending pending = pending(workspace, analysisId, reportDigest, requirements);
      Object dataValue = flow.data().get("designBinding");
      Map<String, Object> dataBinding = dataValue instanceof Map<?, ?> map
         ? stringMap(map) : Map.of();

      boolean durableMatchesCanonical =
         canonicalSha.equals(binding.canonicalSha256())
            && canonicalDigestMatches(canonical, binding);
      boolean flowMatchesDurable = binding.toMap().equals(dataBinding);
      if (durableMatchesCanonical && flowMatchesDurable) {
         return new DesignCheck(binding, false, binding.canonicalSha256(), false);
      }

      // A crash can leave the durable binding new while flow data still points at the old one,
      // or leave the old binding in place after canonical/binding artifacts were staged. The
      // pending marker is consulted before rejecting the flow-data/durable mismatch.
      if (pending != null && canonicalSha.equals(pending.newCanonicalSha())) {
         boolean durableOld = binding.canonicalSha256().equals(pending.oldCanonicalSha());
         boolean durableNew = binding.canonicalSha256().equals(pending.newCanonicalSha());
         boolean flowOld = pending.oldCanonicalSha().equals(
            string(dataBinding.get("canonicalSha256")));
         if (durableNew && !canonicalDigestMatches(canonical, binding)) {
            throw new IllegalStateException(
               "the durable new design binding does not match the pending canonical cases");
         }
         if (durableNew && flowOld) {
            return new DesignCheck(binding, true, pending.oldCanonicalSha(), true);
         }
         if (durableOld && flowMatchesDurable) {
            return new DesignCheck(binding, true, pending.oldCanonicalSha(), false);
         }
      }
      throw new IllegalStateException(
         "the current canonical cases do not match the durable design binding");
   }

   private boolean canonicalDigestMatches(byte[] canonical, DesignBinding binding) {
      try {
         return CaseRevisionService.definitionDigest(MAPPER.readTree(canonical))
            .equals(binding.canonicalDefinitionDigest());
      } catch (RuntimeException e) {
         throw new IllegalStateException("the canonical cases are not valid JSON", e);
      }
   }

   /**
    * Reads and validates the pending recovery marker. It never authorizes a state by itself; the
    * caller must additionally prove the exact canonical/binding/flow-data relationship.
    */
   private Pending pending(Workspace workspace, String analysisId, String reportDigest,
                           ApprovalRecord requirements) {
      Path path = workspace.resolve(PENDING_JSON);
      if (Files.isSymbolicLink(path)
         || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         return null;
      }
      Map<String, Object> pending;
      try {
         pending = parseObject(read(path));
      } catch (RuntimeException e) {
         return null;
      }
      String oldSha = string(pending.get("oldCanonicalSha"));
      String newSha = string(pending.get("newCanonicalSha"));
      if (!PENDING_SCHEMA.equals(string(pending.get("schema")))
         || !analysisId.equals(string(pending.get("analysisId")))
         || !reportDigest.equals(string(pending.get("reportDigest")))
         || !requirements.approvalId().equals(
            string(pending.get("requirementsApprovalId")))
         || !requirements.digest().equals(string(pending.get("requirementsDigest")))
         || oldSha == null || !DIGEST.matcher(oldSha).matches()
         || newSha == null || !DIGEST.matcher(newSha).matches()) {
         return null;
      }
      return new Pending(oldSha, newSha);
   }

   private static Map<String, Object> pendingMarker(String analysisId, String reportDigest,
                                                    ApprovalRecord requirements,
                                                    String oldCanonicalSha,
                                                    String newCanonicalSha) {
      Map<String, Object> pending = new LinkedHashMap<>();
      pending.put("schema", PENDING_SCHEMA);
      pending.put("analysisId", analysisId);
      pending.put("reportDigest", reportDigest);
      pending.put("requirementsApprovalId", requirements.approvalId());
      pending.put("requirementsDigest", requirements.digest());
      pending.put("oldCanonicalSha", oldCanonicalSha);
      pending.put("newCanonicalSha", newCanonicalSha);
      return pending;
   }

   private record Pending(String oldCanonicalSha, String newCanonicalSha) {
   }

   private record DesignCheck(DesignBinding binding, boolean recovering,
                              String originalOldCanonicalSha, boolean durableNew) {
   }

   private TestFlowState auditingState(TestFlowSnapshot flow) {
      if (flow.state() == TestFlowState.AUDITING) {
         return TestFlowState.AUDITING;
      }
      if (flow.state() == TestFlowState.AWAITING_CASE_REVIEW) {
         return TestFlowState.AUDITING;
      }
      try {
         return STATE_MACHINE.transition(flow, TestFlowState.AUDITING).state();
      } catch (IllegalTransitionException e) {
         throw new IllegalStateException(
            "the flow state " + flow.state() + " cannot return to AUDITING", e);
      }
   }

   private TestFlowSnapshot transitionToAuditing(TestFlowSnapshot flow) {
      if (flow.state() == TestFlowState.AUDITING) {
         return flow;
      }
      try {
         if (flow.state() == TestFlowState.AWAITING_CASE_REVIEW) {
            TestFlowSnapshot revising =
               STATE_MACHINE.transition(flow, TestFlowState.CASE_REVISING);
            return STATE_MACHINE.transition(revising, TestFlowState.AUDITING);
         }
         return STATE_MACHINE.transition(flow, TestFlowState.AUDITING);
      } catch (IllegalTransitionException e) {
         throw new IllegalStateException(
            "the flow state " + flow.state() + " cannot return to AUDITING", e);
      }
   }

   // ------------------------------------------------------------------
   // Re-scope and merge
   // ------------------------------------------------------------------

   private Rescope recompute(Workspace workspace, RegressionProjection projection,
                             Map<String, Object> flowData) {
      byte[] baseBytes = read(workspace.resolve(CANONICAL_CASES));
      Map<String, Object> base = parseObject(baseBytes);
      Map<String, Object> priorScope = map(flowData.get(SCOPE_DATA_KEY));
      Map<String, String> priorRowCase = stringMap(priorScope.get("rowCaseIndex"));

      Set<String> currentKeys = new LinkedHashSet<>();
      for (RegressionProjection.Row row : projection.rows()) {
         currentKeys.add(rowKey(row));
      }
      Set<String> retiredIds = new LinkedHashSet<>();
      Map<String, String> unselectedReasons = new LinkedHashMap<>();
      for (Map.Entry<String, String> entry : priorRowCase.entrySet()) {
         if (!currentKeys.contains(entry.getKey()) && entry.getValue() != null) {
            retiredIds.add(entry.getValue());
            unselectedReasons.put(entry.getValue(),
               "removed from changed regression scope");
         }
      }

      List<Map<String, Object>> baseCases = new ArrayList<>();
      for (Map<String, Object> value : maps(base.get("cases"))) {
         String caseId = string(value.get("caseId"));
         if (caseId != null && retiredIds.contains(caseId)
            && CanonicalCase.CANDIDATE.equals(string(value.get("caseSet")))) {
            continue;
         }
         baseCases.add(value);
      }
      boolean baseChanged = !retiredIds.isEmpty();
      Map<String, Object> filteredBase = new LinkedHashMap<>(base);
      filteredBase.put("cases", baseCases);
      byte[] currentBaseBytes = baseChanged ? pretty(filteredBase) : baseBytes;
      JsonNode baseNode = MAPPER.readTree(currentBaseBytes);

      Map<String, String> byKey = new LinkedHashMap<>();
      Set<String> ids = new LinkedHashSet<>();
      for (Map<String, Object> value : baseCases) {
         String caseId = string(value.get("caseId"));
         if (caseId == null || caseId.isBlank()) {
            continue;
         }
         ids.add(caseId);
         byKey.putIfAbsent(string(value.get("module")) + "\u0000"
            + string(value.get("title")), caseId);
      }

      List<String> mergedIds = new ArrayList<>();
      List<String> addedIds = new ArrayList<>();
      Map<String, String> rowCaseIndex = new LinkedHashMap<>();
      List<Map<String, Object>> supplements = new ArrayList<>();
      for (RegressionProjection.Row row : projection.rows()) {
         String key = rowKey(row);
         String caseId = byKey.get(key);
         if (caseId == null) {
            caseId = priorRowCase.get(key);
         }
         if (caseId != null && ids.contains(caseId)) {
            mergedIds.add(caseId);
            rowCaseIndex.put(key, caseId);
            continue;
         }
         caseId = newCaseId(key, ids);
         ids.add(caseId);
         mergedIds.add(caseId);
         addedIds.add(caseId);
         rowCaseIndex.put(key, caseId);
         supplements.add(caseMap(caseId, row, projection));
      }

      byte[] canonical = currentBaseBytes;
      if (!supplements.isEmpty()) {
         Map<String, Object> supplementDocument = new LinkedHashMap<>();
         supplementDocument.put("schema", CanonicalCaseValidator.SCHEMA);
         supplementDocument.put("cases", supplements);
         MergeSupplement supplement = MergeSupplement.fromDocument(
            MAPPER.valueToTree(supplementDocument));
         MergeResult merged = new CaseMerger().merge(baseNode, supplement);
         Map<String, Object> document = new LinkedHashMap<>();
         document.put("schema", CanonicalCaseValidator.SCHEMA);
         if (merged.evidenceLevel() != null) {
            document.put("evidenceLevel", merged.evidenceLevel());
         }
         List<Map<String, Object>> cases = new ArrayList<>();
         for (CanonicalCase value : merged.cases()) {
            cases.add(caseMap(value));
         }
         document.put("cases", cases);
         List<Map<String, Object>> analysis = new ArrayList<>();
         for (JsonNode row : merged.analysis()) {
            analysis.add(map(Json.parseStrict(row.toString())));
         }
         document.put("analysis", analysis);
         JsonNode mergedNode = MAPPER.valueToTree(document);
         List<ValidationIssue> issues = new CanonicalCaseValidator().validate(mergedNode);
         if (!issues.isEmpty()) {
            throw new IllegalStateException(
               "merged canonical cases violate the contract: " + summarize(issues));
         }
         canonical = pretty(document);
      }

      String analysisScopeDigest = projection.scopeDigest();
      String canonicalDigest = Sha256.a(canonical);
      String mapping = mappingString(rowCaseIndex);
      String scopeDigest = Sha256.a(analysisScopeDigest + "\u0000" + canonicalDigest
         + "\u0000" + mapping);
      boolean scopeChanged = !scopeDigest.equals(string(priorScope.get("scopeDigest")));
      return new Rescope(canonical, baseChanged || !supplements.isEmpty(), mergedIds,
         addedIds, rowCaseIndex, analysisScopeDigest, scopeDigest, scopeChanged,
         new ArrayList<>(retiredIds), unselectedReasons);
   }

   private static String rowKey(RegressionProjection.Row row) {
      return row.module() + "\u0000" + row.scenario();
   }

   private static String mappingString(Map<String, String> rowCaseIndex) {
      StringBuilder out = new StringBuilder();
      for (Map.Entry<String, String> entry : rowCaseIndex.entrySet()) {
         out.append(entry.getKey()).append('=').append(entry.getValue()).append(';');
      }
      return out.toString();
   }

   private Map<String, Object> caseMap(String caseId, RegressionProjection.Row row,
                                       RegressionProjection projection) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("caseId", caseId);
      value.put("module", row.module());
      value.put("title", row.scenario());
      value.put("preconditions", "");
      value.put("steps", "");
      value.put("expectedResult", "");
      value.put("priority", "待确认");
      value.put("executionResult", "未执行");
      value.put("caseSet", CanonicalCase.CANDIDATE);
      value.put("gap", "回归建议场景，需 Audit/T 审阅；不得自动执行");
      Map<String, Object> metadata = new LinkedHashMap<>();
      metadata.put("requirementCriteria",
         List.of("regression-scope/" + projection.changeDigest()));
      metadata.put("testPointIds", List.of("regression-scope"));
      metadata.put("sourceCitations", List.of());
      metadata.put("sourceVersions", List.of("regression-report"));
      metadata.put("changeIds", List.of(CanonicalCaseValidator.NO_CHANGE));
      metadata.put("priorityRationale", row.riskReason());
      metadata.put("protocol", "unknown");
      metadata.put("surface", "unknown");
      metadata.put("target", row.module());
      metadata.put("fixtures", List.of());
      metadata.put("assertionPlan",
         List.of(row.testSuggestion() == null || row.testSuggestion().isBlank()
            ? "验证回归场景" : row.testSuggestion()));
      metadata.put("oracle", "Audit/T 必须批准可观察的预期结果");
      metadata.put("mockPolicy", "none");
      metadata.put("destructive", false);
      metadata.put("evidencePlan", List.of(SCOPE_JSON));
      metadata.put("caseType", "unclassified");
      Map<String, Object> automation = new LinkedHashMap<>();
      automation.put("candidate", "unassessed");
      automation.put("layer", "none");
      automation.put("status", "not_implemented");
      automation.put("reason", "回归建议场景需 Audit/T 批准后方可进入 authoring");
      automation.put("script_ref", "");
      automation.put("evidence_ref", "");
      metadata.put("automation", automation);
      value.put("metadata", metadata);
      return value;
   }

   private static Map<String, Object> caseMap(CanonicalCase value) {
      Map<String, Object> caseValue = new LinkedHashMap<>();
      caseValue.put("caseId", value.caseId());
      caseValue.put("module", value.module());
      caseValue.put("title", value.title());
      caseValue.put("preconditions", value.preconditions());
      caseValue.put("steps", value.steps());
      caseValue.put("expectedResult", value.expectedResult());
      caseValue.put("priority", value.priority());
      caseValue.put("executionResult", value.executionResult());
      caseValue.put("caseSet", value.caseSet());
      if (value.gap() != null) {
         caseValue.put("gap", value.gap());
      }
      caseValue.put("metadata", new LinkedHashMap<>(value.metadata()));
      return caseValue;
   }

   private static String newCaseId(String key, Set<String> ids) {
      String base = "REG-" + Sha256.a(key).substring(0, 12).toUpperCase(Locale.ROOT);
      String candidate = base;
      int index = 2;
      while (ids.contains(candidate)) {
         candidate = base + "-" + index++;
      }
      return candidate;
   }

   // ------------------------------------------------------------------
   // Scope artifacts
   // ------------------------------------------------------------------

   private Map<String, Object> scopeData(String flowId, ScopeSource source,
                                         ApprovalRecord requirements, Rescope rescope) {
      RegressionProjection projection = source.projection();
      Map<String, Object> scope = new LinkedHashMap<>();
      scope.put("schema", SCOPE_STATE_SCHEMA);
      scope.put("flowId", flowId);
      scope.put("analysisId", source.regressionAnalysisId());
      scope.put("reportDigest", source.regressionDigest());
      if (!source.carrier().analysisId().equals(source.regressionAnalysisId())) {
         scope.put("carrierAnalysisId", source.carrier().analysisId());
         scope.put("carrierReportDigest", source.carrier().reportDigest());
      }
      scope.put("scopeDigest", rescope.scopeDigest());
      scope.put("analysisScopeDigest", rescope.analysisScopeDigest());
      scope.put("changeDigest", projection.changeDigest());
      scope.put("requirementsApprovalId", requirements.approvalId());
      scope.put("requirementsDigest", requirements.digest());
      scope.putAll(projection.toMap());
      scope.put("mustTest", scopeItems(projection, Set.of(RegressionRiskPolicy.P0)));
      scope.put("suggested", scopeItems(projection, Set.of(RegressionRiskPolicy.P1)));
      scope.put("sampled", scopeItems(projection, Set.of(
         RegressionRiskPolicy.P2, RegressionRiskPolicy.P3)));
      scope.put("unselectedReasons", rescope.unselectedReasons());
      scope.put("ruleCoverage", ruleCoverage(projection));
      scope.put("mergedCaseIds", rescope.mergedCaseIds());
      scope.put("addedCaseIds", rescope.addedCaseIds());
      scope.put("retiredCaseIds", rescope.retiredCaseIds());
      scope.put("rowCaseIndex", rescope.rowCaseIndex());
      scope.put("auditRequired", true);
      scope.put("caseApprovalRequired", true);
      scope.put("releaseDecision", null);
      scope.put("executionResult", null);
      scope.put("businessTestVerdict", null);
      return scope;
   }

   private static List<String> scopeItems(RegressionProjection projection, Set<String> risks) {
      List<String> items = new ArrayList<>();
      for (RegressionProjection.Row row : projection.rows()) {
         if (risks.contains(row.risk())) {
            items.add(row.module() + "/" + row.scenario());
         }
      }
      return items;
   }

   /**
    * Evidence-backed rule/module coverage for the execution report's section 10. It is derived
    * from the persisted module relations and historical matches, never from a re-run search.
    */
   private static List<String> ruleCoverage(RegressionProjection projection) {
      Set<String> coverage = new LinkedHashSet<>();
      for (RegressionProjection.ModuleRelation relation : projection.moduleRelations()) {
         coverage.add("module:" + relation.module() + ":" + relation.relation()
            + ":" + relation.evidenceRef());
      }
      for (HistoricalSearchResult.Match match : projection.historySearch().matches()) {
         coverage.add("history:" + match.bugId() + ":" + match.risk());
      }
      coverage.add("change:" + projection.changeDigest());
      return new ArrayList<>(coverage);
   }

   private String scopeMarkdown(ScopeSource source, RegressionProjection projection,
                                Rescope rescope) {
      StringBuilder out = new StringBuilder();
      out.append("# 回归范围导入\n\n");
      out.append("> 主流程导入范围。仅在 initial Design 后合并 canonical cases，必须重新 Audit 并由 T ")
         .append("批准后才能进入 authoring/执行；本文件不产生发布决定或业务测试判定。\n\n");
      out.append("## 导入身份\n\n");
      out.append("| Field | Value |\n|---|---|\n");
      out.append("| analysisId | ").append(cell(source.regressionAnalysisId())).append(" |\n");
      out.append("| reportDigest | ").append(cell(source.regressionDigest())).append(" |\n");
      if (!source.carrier().analysisId().equals(source.regressionAnalysisId())) {
         out.append("| carrierAnalysisId | ").append(cell(source.carrier().analysisId()))
            .append(" |\n");
         out.append("| carrierReportDigest | ").append(cell(source.carrier().reportDigest()))
            .append(" |\n");
      }
      out.append("| scopeDigest | ").append(cell(rescope.scopeDigest())).append(" |\n");
      out.append("| changeDigest | ")
         .append(cell(projection.changeDigest())).append(" |\n\n");
      out.append(projection.markdown()).append('\n');
      out.append("## 选择与排除\n\n");
      out.append("- 必须测试：")
         .append(cell(String.join(", ", scopeItems(projection,
            Set.of(RegressionRiskPolicy.P0))))).append('\n');
      out.append("- 建议重点：")
         .append(cell(String.join(", ", scopeItems(projection,
            Set.of(RegressionRiskPolicy.P1))))).append('\n');
      out.append("- 可选抽测：")
         .append(cell(String.join(", ", scopeItems(projection,
            Set.of(RegressionRiskPolicy.P2, RegressionRiskPolicy.P3))))).append('\n');
      out.append("- 未选原因：")
         .append(cell(rescope.unselectedReasons().toString())).append('\n');
      out.append("- 规则覆盖：")
         .append(cell(String.join(", ", ruleCoverage(projection)))).append("\n\n");
      out.append("已合并用例：")
         .append(cell(String.join(", ", rescope.mergedCaseIds()))).append("\n");
      return out.toString();
   }

   // ------------------------------------------------------------------
   // Helpers
   // ------------------------------------------------------------------

   private record Rescope(byte[] canonicalBytes, boolean canonicalChanged,
                          List<String> mergedCaseIds, List<String> addedCaseIds,
                          Map<String, String> rowCaseIndex, String analysisScopeDigest,
                          String scopeDigest, boolean scopeChanged,
                          List<String> retiredCaseIds,
                          Map<String, String> unselectedReasons) {
   }

   private static void validate(String value, Pattern pattern, String name) {
      if (value == null || !pattern.matcher(value).matches()) {
         throw new IllegalArgumentException("invalid " + name + ": " + value);
      }
   }

   private static String summarize(List<ValidationIssue> issues) {
      List<String> values = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         values.add(issue.code() + ": " + issue.message());
      }
      return String.join("; ", values);
   }

   private static byte[] read(Path path) {
      if (Files.isSymbolicLink(path)
         || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw new IllegalStateException("regression import artifact is missing: " + path);
      }
      try {
         return Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read regression import artifact: " + path, e);
      }
   }

   private static Map<String, Object> parseObject(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException("regression import artifact is not a JSON object");
      }
      return stringMap(map);
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static Map<String, Object> map(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return Map.of();
      }
      return stringMap(map);
   }

   private static List<Map<String, Object>> maps(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<Map<String, Object>> values = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof Map<?, ?> map) {
            values.add(stringMap(map));
         }
      }
      return values;
   }

   private static Map<String, Object> stringMap(Map<?, ?> map) {
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }

   private static Map<String, String> stringMap(Object value) {
      Map<String, String> values = new LinkedHashMap<>();
      if (value instanceof Map<?, ?> map) {
         map.forEach((key, item) -> {
            if (item instanceof String text) {
               values.put(String.valueOf(key), text);
            }
         });
      }
      return values;
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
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
}
