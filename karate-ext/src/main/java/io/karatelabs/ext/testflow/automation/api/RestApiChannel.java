package io.karatelabs.ext.testflow.automation.api;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AuthoringContext;
import io.karatelabs.ext.testflow.automation.AuthoringResult;
import io.karatelabs.ext.testflow.automation.AutomationChannel;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.AutomationManifestValidator;
import io.karatelabs.ext.testflow.automation.ChannelCapabilities;
import io.karatelabs.ext.testflow.automation.ChannelContext;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import io.karatelabs.gherkin.Feature;
import io.karatelabs.gherkin.FeatureSection;
import io.karatelabs.gherkin.Scenario;
import io.karatelabs.gherkin.Step;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/**
 * Restricted REST/API authoring channel built around {@code ApiTest}'s project/source model, not
 * the interactive {@code ApiToolkit}.
 *
 * <p>Routing is only eligibility. {@link #author(AuthoringContext)} re-reads the persisted flow
 * under the flow lock immediately before writing: the exact T approval record, its snapshot, the
 * selected ids and execution policy must still match, and the current canonical case definition
 * digest must equal the approved digest. Only an explicit {@code automation.candidate=yes} case is
 * eligible. The feature is rendered from the approved expectation only; imported Postman/curl/HAR
 * or scaffold assets can be supplied as candidate evidence but can never add an expectation. The
 * saved manifest is built from the exact final bytes and a deterministic, source-bound technical
 * review artifact is written for Task 4.</p>
 */
public final class RestApiChannel implements AutomationChannel {

   public static final String CHANNEL_ID = "rest-api";
   public static final String FEATURE_DIRECTORY = "automation/features";
   /** Explicit candidate-source asset key; it is evidence, never approval. */
   public static final String FEATURE_ASSET = "feature";

   private static final Pattern CASE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern APPROVAL_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern ABSOLUTE_URL =
      Pattern.compile("(?i)https?://([^/\\s'\"?#]+)");
   private static final Pattern RESPONSE_ASSERTION_PREFIX = Pattern.compile(
      "(?i)^(\\s*(?:\\*|Given|When|Then|And|But)\\s+match\\s+response(?:\\.body)?"
         + "\\.[A-Za-z_][A-Za-z0-9_]*\\s*==\\s*)(.*)$");
   private static final Set<String> MOBILE_PROTOCOLS = Set.of("mobile", "appium");
   private static final Set<String> MOBILE_SURFACES = Set.of(
      "mobile", "native", "native-mobile", "appium", "ios", "android");
   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private final ApiAssertionMapper mapper = new ApiAssertionMapper();
   private final ApiTechnicalReviewGate reviewGate = new ApiTechnicalReviewGate();

   @Override
   public String id() {
      return CHANNEL_ID;
   }

   @Override
   public boolean supports(CanonicalCase testCase) {
      if (testCase == null || !testCase.formal()) {
         return false;
      }
      if (!"yes".equals(automationCandidate(testCase))) {
         return false;
      }
      if (!"api".equalsIgnoreCase(testCase.metadataText("caseType"))) {
         return false;
      }
      String protocol = lower(testCase.metadataText("protocol"));
      String surface = lower(testCase.metadataText("surface"));
      String layer = lower(text(testCase.metadataMap("automation").get("layer")));
      if (MOBILE_PROTOCOLS.contains(protocol) || MOBILE_SURFACES.contains(surface)
         || MOBILE_SURFACES.contains(layer) || "performance".equals(layer)) {
         return false;
      }
      return Set.of("rest", "http", "https").contains(protocol) && "api".equals(surface);
   }

   @Override
   public ChannelCapabilities capabilities(ChannelContext context) {
      return new ChannelCapabilities(CHANNEL_ID, "rest", List.of("api"), "", true,
         true, true, false, false, false, false);
   }

   @Override
   public AuthoringResult author(AuthoringContext context) {
      Objects.requireNonNull(context, "context");
      FlowStore store = new FlowStore(context.workspace());
      try {
         return store.withLock(() -> authorLocked(context, store, null));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("REST authoring failed", e);
      }
   }

   /** Indexed migration/link candidates re-enter the same exact T, source and technical-review guard. */
   public AuthoringResult authorImported(AuthoringContext context, String candidateSource) {
      return authorCandidate(context, candidateSource);
   }

   /**
    * Candidate-source variant used by {@link ApiAuthoringExtension}. It runs exactly the same
    * persisted-approval and final-byte checks as {@link #author(AuthoringContext)}.
    */
   AuthoringResult authorCandidate(AuthoringContext context, String candidateSource) {
      Objects.requireNonNull(context, "context");
      Objects.requireNonNull(candidateSource, "candidateSource");
      byte[] bytes = candidateSource.getBytes(StandardCharsets.UTF_8);
      FlowStore store = new FlowStore(context.workspace());
      try {
         return store.withLock(() -> authorLocked(context, store, bytes));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("REST authoring failed", e);
      }
   }

   private AuthoringResult authorLocked(AuthoringContext context, FlowStore store,
                                        byte[] explicitSource) {
      CanonicalCase current = validateCurrentAuthorization(context, store);
      String candidate = automationCandidate(current);

      byte[] candidateBytes;
      if (explicitSource != null) {
         candidateBytes = explicitSource;
      } else {
         try {
            candidateBytes = candidateBytes(context, current);
         } catch (RuntimeException e) {
            return notImplemented(current, candidate, List.of(ValidationIssue.of(
               "approved.expectation.incomplete", message(e))));
         }
      }
      FeatureSource source = FeatureSource.of(candidateBytes);
      if (source.text() == null || !source.editable()) {
         return notImplemented(current, candidate, List.of(ValidationIssue.of(
            "source.uneditable", source.notEditable())));
      }
      List<ValidationIssue> policyIssues = candidatePolicyIssues(current,
         context.channelContext(), context.executionPolicy(), source.text());
      if (!policyIssues.isEmpty()) {
         throw new SecurityException(policyIssues.get(0).message());
      }

      TechnicalReviewResult preReview = reviewGate.review(current, source);
      if (!preReview.passed()) {
         return notImplemented(current, candidate, preReview.issues());
      }

      String relative = FEATURE_DIRECTORY + "/" + current.caseId() + ".feature";
      byte[] finalBytes = source.bytes();
      String sourceDigest = Sha256.a(finalBytes);
      List<String> criteria = approvedCriteria(current);
      AutomationManifest manifest = new AutomationManifest(current.caseId(),
         AutomationManifest.caseDigest(current), relative,
         mapper.scenarioStableIds(current, source), criteria,
         mapper.assertionIds(current, source), sourceDigest,
         AutomationManifest.IMPLEMENTED, AutomationManifest.NOT_VALIDATED, "", List.of(),
         List.of(), AutomationManifest.RunProjection.empty());
      List<ValidationIssue> manifestIssues = new AutomationManifestValidator()
         .validate(manifest);
      if (!manifestIssues.isEmpty()) {
         throw new IllegalStateException("the authored manifest is invalid: "
            + AutomationManifestValidator.class.getSimpleName() + " " + codes(manifestIssues));
      }

      ArtifactRef written = context.workspace().replaceAtomic(relative, finalBytes);
      byte[] saved = read(context.workspace(), relative);
      if (!Arrays.equals(finalBytes, saved)) {
         throw new IllegalStateException(
            "the saved REST source bytes differ from the reviewed final bytes: " + relative);
      }
      if (!written.sha256().equals(Sha256.a(saved)) || written.size() != saved.length) {
         throw new IllegalStateException(
            "the published REST source digest does not match the saved bytes: " + relative);
      }

      FeatureSource finalSource = FeatureSource.of(saved);
      TechnicalReviewResult review = reviewGate.review(current, finalSource);
      if (!review.covers(written.sha256())) {
         throw new IllegalStateException(
            "the exact final saved bytes do not pass the built-in technical review: " + relative);
      }
      ArtifactRef reviewArtifact = review.persist(context.workspace());
      return new AuthoringResult(manifest,
         List.of(written, reviewArtifact), false, candidate);
   }

   /**
    * Revalidates authorization against the persisted flow under the existing lock. A routing
    * decision or a constructed {@link AuthoringContext} is never authorization.
    */
   private CanonicalCase validateCurrentAuthorization(AuthoringContext context, FlowStore store) {
      Workspace workspace = context.workspace();
      TestFlowSnapshot flow = store.load();
      if (flow.mode() == TestFlowMode.ANALYSIS) {
         throw new SecurityException("analysis-only flows cannot author REST automation");
      }
      if (flow.state() != TestFlowState.AUTHORING) {
         throw new SecurityException(
            "REST authoring requires the persisted AUTHORING state, not " + flow.state().name());
      }
      if (!flow.flowId().equals(workspace.flowId())) {
         throw new SecurityException("authoring context workspace does not match the flow state");
      }

      ApprovalService approvals = new ApprovalService(workspace.projectRoot());
      ApprovalRecord persisted = approvals.casesApproval(workspace.flowId());
      if (persisted == null || !persisted.equals(context.approval())) {
         throw new SecurityException(
            "the supplied case approval is not the current persisted T approval");
      }
      verifyApprovalSnapshot(workspace, context.approval(), context);
      Map<String, Object> record = approvalRecord(workspace, context.approval());
      validateSelectionAndPolicy(context, record);
      if (!approvals.isCurrentCases(context.approval())) {
         throw new SecurityException(
            "the persisted T definition digest does not recompute to the supplied approval");
      }

      CanonicalCase current = currentCase(workspace, context.testCase().caseId());
      String currentDigest = AutomationManifest.caseDigest(current);
      if (!currentDigest.equals(context.approvedCaseDigest())) {
         throw new SecurityException(
            "the approved case digest no longer matches the persisted canonical case: "
               + current.caseId());
      }
      if (!AutomationManifest.caseDigest(context.testCase()).equals(currentDigest)) {
         throw new SecurityException(
            "the authoring context case definition differs from the persisted case");
      }
      if (!"yes".equals(automationCandidate(current))) {
         throw new SecurityException(
            "authoring requires explicit automation.candidate=yes, not "
               + automationCandidate(current));
      }
      if (!supports(current)) {
         throw new SecurityException(
            "the current persisted case is not eligible for the REST API channel: "
               + current.caseId());
      }
      validateProtocolAuthorization(context.executionPolicy(), current);
      validateSecretReferences(context);
      return current;
   }

   private void verifyApprovalSnapshot(Workspace workspace, ApprovalRecord approval,
                                       AuthoringContext context) {
      Path snapshot;
      try {
         snapshot = workspace.resolve(approval.snapshot().path());
      } catch (RuntimeException e) {
         throw new SecurityException("the approval snapshot is outside the flow workspace", e);
      }
      if (!Files.isRegularFile(snapshot)) {
         throw new SecurityException("the case approval snapshot is missing");
      }
      byte[] bytes;
      try {
         bytes = Files.readAllBytes(snapshot);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the case approval snapshot", e);
      }
      if (!approval.snapshot().sha256().equals(Sha256.a(bytes))
         || approval.snapshot().size() != bytes.length) {
         throw new SecurityException("the case approval snapshot bytes have changed");
      }
      Map<String, Object> snapshotValue = parseObject(bytes, snapshot);
      if (!"karate-test-flow-approval/v1".equals(snapshotValue.get("schema"))
         || !ApprovalRecord.KIND_CASES.equals(snapshotValue.get("kind"))
         || !approval.digest().equals(snapshotValue.get("digest"))
         || !workspace.flowId().equals(snapshotValue.get("flowId"))) {
         throw new SecurityException("the case approval snapshot does not match the approval");
      }
      Set<String> snapshotSelected = new LinkedHashSet<>(
         strings(snapshotValue.get("selectedCaseIds")));
      if (!snapshotSelected.equals(new LinkedHashSet<>(context.selectedCaseIds()))) {
         throw new SecurityException(
            "the approval snapshot selection does not match the authoring context");
      }
      if (!asMap(snapshotValue.get("executionPolicy"))
         .equals(policyMap(context.executionPolicy()))) {
         throw new SecurityException(
            "the approval snapshot execution policy does not match the authoring context");
      }
   }

   private Map<String, Object> approvalRecord(Workspace workspace, ApprovalRecord approval) {
      String approvalId = approval.approvalId();
      if (approvalId == null || !APPROVAL_ID.matcher(approvalId).matches()) {
         throw new SecurityException("the approval id is not a safe stable id");
      }
      Path path;
      try {
         path = workspace.resolve("approvals/cases-" + approvalId + ".json");
      } catch (RuntimeException e) {
         throw new SecurityException("the case approval record is outside the flow workspace", e);
      }
      if (!Files.isRegularFile(path)) {
         throw new SecurityException("the persisted case approval record is missing");
      }
      try {
         return parseObject(Files.readAllBytes(path), path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the case approval record", e);
      }
   }

   private void validateSelectionAndPolicy(AuthoringContext context,
                                           Map<String, Object> record) {
      Set<String> persistedIds = new LinkedHashSet<>(strings(record.get("selectedCaseIds")));
      if (!persistedIds.equals(new LinkedHashSet<>(context.selectedCaseIds()))) {
         throw new SecurityException(
            "the authoring selection no longer matches the persisted T selection");
      }
      Map<String, Object> persistedPolicy = asMap(record.get("executionPolicy"));
      if (!persistedPolicy.equals(policyMap(context.executionPolicy()))) {
         throw new SecurityException(
            "the authoring execution policy no longer matches the persisted T policy");
      }
      Object kind = record.get("kind");
      if (!ApprovalRecord.KIND_CASES.equals(kind)) {
         throw new SecurityException("the persisted approval is not a case (T) approval");
      }
   }

   private CanonicalCase currentCase(Workspace workspace, String caseId) {
      if (caseId == null || !CASE_ID.matcher(caseId).matches()) {
         throw new SecurityException("the case id is not a safe stable id: " + caseId);
      }
      Path path = workspace.resolve("design/canonical-cases.json");
      if (!Files.isRegularFile(path)) {
         throw new SecurityException("the persisted canonical cases are missing");
      }
      Map<String, Object> document;
      try {
         document = parseObject(Files.readAllBytes(path), path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the persisted canonical cases", e);
      }
      List<CanonicalCase> cases;
      try {
         cases = new CanonicalCaseValidator().read(MAPPER.valueToTree(document));
      } catch (RuntimeException e) {
         throw new SecurityException("the persisted canonical cases are not valid: "
            + message(e), e);
      }
      for (CanonicalCase value : cases) {
         if (caseId.equals(value.caseId())) {
            return value;
         }
      }
      throw new SecurityException(
         "the authored case is not in the persisted approved canonical set: " + caseId);
   }

   private void validateProtocolAuthorization(CaseApprovalRequest.ExecutionPolicy policy,
                                              CanonicalCase testCase) {
      String protocol = lower(testCase.metadataText("protocol"));
      if (protocol.isBlank()) {
         throw new SecurityException("the approved case has no protocol");
      }
      Set<String> allowed = new LinkedHashSet<>();
      for (String value : policy.protocols()) {
         allowed.add(lower(value));
      }
      if (!allowed.contains(protocol)
         && !(Set.of("http", "https").contains(protocol) && allowed.contains("rest"))) {
         throw new SecurityException(
            "the execution policy does not authorize the approved protocol '" + protocol + "'");
      }
   }

   /**
    * Shared by authoring, model save and model validation so all paths apply one policy.
    * Checks run on parsed request-bearing steps/bodies only; response assertion literals cannot
    * be misread as targets or secrets.
    */
   static List<ValidationIssue> candidatePolicyIssues(CanonicalCase testCase,
                                                      ChannelContext channelContext,
                                                      CaseApprovalRequest.ExecutionPolicy policy,
                                                      String source) {
      List<ValidationIssue> issues = new ArrayList<>();
      FeatureSource candidateSource = FeatureSource.of(source);
      if (containsNonResponseRawSecret(source, candidateSource.feature())) {
         issues.add(ValidationIssue.of("source.rawSecret",
            "the candidate source contains a recognized raw secret outside approved response "
               + "assertion literals; use a secret:// reference"));
      }
      ApiAssertionMapper.Inspection inspection = new ApiAssertionMapper().inspect(testCase,
         candidateSource);
      for (ApiAssertionMapper.ScenarioFacts facts : inspection.scenarios()) {
         if (facts.unresolvedPath()) {
            issues.add(ValidationIssue.of("request.path.unresolved",
               "the candidate target is variable-built and cannot be resolved from approved "
                  + "evidence"));
         }
         for (String path : facts.paths()) {
            if (ChannelContext.containsRawSecret(path)) {
               issues.add(ValidationIssue.of("source.rawSecret",
                  "the candidate request target contains a recognized raw secret value"));
            }
            Matcher matcher = ABSOLUTE_URL.matcher(path);
            if (matcher.find()) {
               String host = matcher.group(1).toLowerCase(Locale.ROOT);
               int colon = host.indexOf(':');
               if (colon >= 0) {
                  host = host.substring(0, colon);
               }
               if (!hostAllowed(host, policy.allowedHosts())) {
                  issues.add(ValidationIssue.of("request.target.notAllowed",
                     "the candidate source targets a host outside the approved execution "
                        + "policy: " + host));
               }
            }
         }
         for (String body : facts.requestBodies()) {
            if (ChannelContext.containsRawSecret(body)) {
               issues.add(ValidationIssue.of("source.rawSecret",
                  "the candidate request body contains a recognized raw secret value; use a "
                     + "secret:// reference"));
            }
         }
      }
      String approvedPath;
      try {
         approvedPath = new ApiAssertionMapper().approved(testCase).path();
      } catch (RuntimeException e) {
         approvedPath = "";
      }
      if (!approvedPath.isBlank() && !approvedPath.startsWith("http://")
         && !approvedPath.startsWith("https://") && !approvedTargetKnown(testCase, channelContext)) {
         issues.add(ValidationIssue.of("request.target.unresolved",
            "a relative approved path needs explicit approved target evidence"));
      }
      return issues;
   }

   /**
    * Scans all source regions except the exact literal token of a parsed response-assertion step.
    * Mask eligibility comes only from parsed Feature/Scenario/Step line identities, never from a
    * raw-line prefix: a response-looking line inside a docstring, feature description or comment
    * is not an assertion and is fully scanned.
    */
   private static boolean containsNonResponseRawSecret(String source, Feature feature) {
      Set<Integer> assertionLines = responseAssertionLines(feature);
      String[] lines = source.split("\\R", -1);
      for (int index = 0; index < lines.length; index++) {
         String line = lines[index];
         Matcher response = null;
         if (assertionLines.contains(index + 1)) {
            response = RESPONSE_ASSERTION_PREFIX.matcher(line);
         }
         if (response == null || !response.matches()) {
            if (ChannelContext.containsRawSecret(line)) {
               return true;
            }
            continue;
         }
         String prefix = response.group(1);
         String rest = response.group(2);
         int literalEnd = responseLiteralEnd(rest);
         String remainder = literalEnd < 0 ? rest : rest.substring(literalEnd);
         if (ChannelContext.containsRawSecret(prefix)
            || ChannelContext.containsRawSecret(remainder)) {
            return true;
         }
      }
      return false;
   }

   /** 1-based source lines of real parsed response body equality-assertion steps. */
   private static Set<Integer> responseAssertionLines(Feature feature) {
      Set<Integer> lines = new LinkedHashSet<>();
      if (feature == null || feature.getSections() == null) {
         return lines;
      }
      for (FeatureSection section : feature.getSections()) {
         if (section == null || section.isOutline()) {
            continue;
         }
         Scenario scenario = section.getScenario();
         if (scenario == null || scenario.getSteps() == null) {
            continue;
         }
         for (Step step : scenario.getSteps()) {
            if (step != null && step.getLine() > 0
               && ApiAssertionMapper.isResponseBodyAssertionStep(step)) {
               lines.add(step.getLine());
            }
         }
      }
      return lines;
   }

   /** End offset of the exact response literal token so only that token is masked. */
   private static int responseLiteralEnd(String rest) {
      int start = 0;
      while (start < rest.length() && Character.isWhitespace(rest.charAt(start))) {
         start++;
      }
      if (start >= rest.length()) {
         return -1;
      }
      char first = rest.charAt(start);
      if (first == '\'' || first == '"') {
         boolean escape = false;
         for (int index = start + 1; index < rest.length(); index++) {
            char value = rest.charAt(index);
            if (escape) {
               escape = false;
            } else if (value == '\\') {
               escape = true;
            } else if (value == first) {
               return index + 1;
            }
         }
         return -1;
      }
      if (first == '{' || first == '[') {
         return balancedTokenEnd(rest, start);
      }
      Matcher scalar = Pattern.compile("(?i)^(?:-?\\d+(?:\\.\\d+)?|true|false|null)")
         .matcher(rest.substring(start));
      return scalar.find() ? start + scalar.end() : -1;
   }

   private static int balancedTokenEnd(String text, int start) {
      int depth = 0;
      char quote = 0;
      boolean escape = false;
      for (int index = start; index < text.length(); index++) {
         char value = text.charAt(index);
         if (quote != 0) {
            if (escape) {
               escape = false;
            } else if (value == '\\') {
               escape = true;
            } else if (value == quote) {
               quote = 0;
            }
            continue;
         }
         if (value == '\'' || value == '"') {
            quote = value;
         } else if (value == '{' || value == '[') {
            depth++;
         } else if (value == '}' || value == ']') {
            depth--;
            if (depth == 0) {
               return index + 1;
            }
         }
      }
      return -1;
   }

   private static boolean approvedTargetKnown(CanonicalCase testCase,
                                              ChannelContext channelContext) {
      if (!testCase.metadataText("target").isBlank()) {
         return true;
      }
      for (String key : List.of("target", "baseUrl", "base_url", "host")) {
         Object value = channelContext.targetEvidence().get(key);
         if (value instanceof String text && !text.isBlank()) {
            return true;
         }
      }
      return false;
   }

   private static boolean hostAllowed(String host, List<String> allowedHosts) {
      for (String allowed : allowedHosts) {
         String value = lower(allowed);
         if (value.equals(host)) {
            return true;
         }
         if (value.startsWith("*.") && host.endsWith(value.substring(1))
            && host.length() > value.length() - 1) {
            return true;
         }
      }
      return false;
   }

   private void validateSecretReferences(AuthoringContext context) {
      Set<String> supplied = new LinkedHashSet<>(context.channelContext().secretReferences());
      for (String reference : context.executionPolicy().secretReferences()) {
         if (ChannelContext.isRecognizedRawSecret(reference)) {
            throw new SecurityException(
               "the execution policy carries a raw secret value; only references are allowed");
         }
         String translated = reference.startsWith("secret://")
            ? reference : "secret://" + reference;
         if (!supplied.contains(translated)) {
            throw new SecurityException(
               "the execution policy secret reference was not supplied explicitly: "
                  + mask(translated));
         }
      }
      for (String reference : supplied) {
         if (!ChannelContext.isExplicitSecretReference(reference)) {
            throw new SecurityException(
               "channel secret references must be explicit secret:// references");
         }
      }
   }

   private byte[] candidateBytes(AuthoringContext context, CanonicalCase testCase) {
      Object asset = context.channelContext().protocolAssets().get(FEATURE_ASSET);
      if (asset instanceof String text) {
         return text.getBytes(StandardCharsets.UTF_8);
      }
      if (asset != null) {
         throw new IllegalArgumentException(
            "the candidate feature asset must be text, not " + asset.getClass().getSimpleName());
      }
      return mapper.renderFeature(testCase).getBytes(StandardCharsets.UTF_8);
   }

   private AuthoringResult notImplemented(CanonicalCase testCase, String candidate,
                                          List<ValidationIssue> issues) {
      StringBuilder limitation = new StringBuilder();
      for (ValidationIssue issue : issues) {
         if (limitation.length() > 0) {
            limitation.append("; ");
         }
         limitation.append(issue.code()).append(": ").append(issue.message());
      }
      return new AuthoringResult(AutomationManifest.notImplemented(testCase,
         limitation.toString()), List.of(), false, candidate);
   }

   private List<String> approvedCriteria(CanonicalCase testCase) {
      return mapper.approved(testCase).criteria();
   }

   private static String automationCandidate(CanonicalCase testCase) {
      return text(testCase.metadataMap("automation").get("candidate"));
   }

   private static byte[] read(Workspace workspace, String relative) {
      try {
         return Files.readAllBytes(workspace.resolve(relative));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read saved REST source: " + relative, e);
      }
   }

   private static Map<String, Object> parseObject(byte[] bytes, Path path) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new SecurityException(path + " must contain a JSON object");
      }
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }

   private static Map<String, Object> policyMap(CaseApprovalRequest.ExecutionPolicy policy) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("targetEnvironment", policy.targetEnvironment());
      value.put("allowedHosts", policy.allowedHosts());
      value.put("protocols", policy.protocols());
      value.put("browsers", policy.browsers());
      value.put("accountRoles", policy.accountRoles());
      value.put("secretReferences", policy.secretReferences());
      value.put("allowedWriteCaseIds", policy.allowedWriteCaseIds());
      value.put("allowedCleanupCaseIds", policy.allowedCleanupCaseIds());
      value.put("mockPolicy", policy.mockPolicy());
      value.put("maxRetries", policy.maxRetries());
      value.put("maxRepairs", policy.maxRepairs());
      return value;
   }

   private static Map<String, Object> asMap(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return Map.of();
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }

   private static List<String> strings(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<String> copy = new ArrayList<>();
      for (Object item : list) {
         if (item instanceof String text) {
            copy.add(text);
         }
      }
      return copy;
   }

   private static String text(Object value) {
      return value instanceof String text ? text : "";
   }

   private static String lower(String value) {
      return value == null ? "" : value.toLowerCase(Locale.ROOT);
   }

   private static String message(Throwable throwable) {
      String message = throwable == null ? null : throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable == null ? "unknown error" : throwable.getClass().getSimpleName() : message;
   }

   private static List<String> codes(List<ValidationIssue> issues) {
      List<String> codes = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         codes.add(issue.code());
      }
      return codes;
   }


   private static String mask(String reference) {
      int slash = reference.lastIndexOf('/');
      return slash > "secret://".length()
         ? reference.substring(0, slash) + "/***" : "secret://***";
   }
}
