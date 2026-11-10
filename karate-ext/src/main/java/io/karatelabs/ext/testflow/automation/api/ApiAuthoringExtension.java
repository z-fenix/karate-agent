package io.karatelabs.ext.testflow.automation.api;

import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.max.jsapi.ApiTest;
import io.karatelabs.ext.agent.runtime.AgentExtension;
import io.karatelabs.ext.testflow.automation.AuthoringContext;
import io.karatelabs.ext.testflow.automation.AuthoringResult;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.js.JavaInvokable;
import io.karatelabs.js.SimpleObject;
import io.karatelabs.js.Terms;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Stage-specific REST authoring extension.
 *
 * <p>It is deliberately built around the non-interactive {@link ApiTest} project model instead
 * of the interactive {@code ApiToolkit}: the model may inspect the approved expectation, inspect
 * the current authored source, validate a candidate and publish a candidate only into the approved
 * test directory. It cannot send requests, use a live session, invoke shell/network tools, read
 * approvals or mutate flow state. Imported assets are evidence only.</p>
 */
public final class ApiAuthoringExtension implements AgentExtension {

   private static final Pattern CASE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");

   private final ApiTest apiTest;
   private final AuthoringContext context;
   private final ApiTechnicalReviewGate reviewGate = new ApiTechnicalReviewGate();

   public ApiAuthoringExtension(ApiTest apiTest, AuthoringContext context) {
      this.apiTest = Objects.requireNonNull(apiTest, "apiTest");
      this.context = Objects.requireNonNull(context, "context");
   }

   @Override
   public String promptFragment() {
      return "Author REST automation only through Api.*. The approved canonical case is the only "
         + "source of business expectations: never add a status, business code, body field, method, "
         + "path or request from a Postman collection, curl command, HAR capture, scaffold or "
         + "observed response. Anchor every approved criterion with a leaf @req=ID/criterion tag; a "
         + "bare parent does not cover a criterion. Use exact approved literal values for status, "
         + "business code and body assertions (never a presence-only #notnull check), keep stable "
         + "scenario/assertion ids, and call Api.validateCandidate before Api.saveCandidate. "
         + "Only exact @scenario=, @assertion= and leaf @req= tags are allowed; unknown or control "
         + "tags and unsupported executable steps fail closed. Never use print/logging steps, and "
         + "never place a recognized raw secret in comments, names, tags or request text; only an "
         + "approved response-assertion literal is exempt. The built-in technical review binds "
         + "to the exact final bytes and leaves the manifest not-validated for Task 4. Do not use "
         + "ApiToolkit, live sessions, shell or network tools.";
   }

   @Override
   public Map<String, Object> bindings() {
      SimpleObject api = new SimpleObject() {
         @Override
         public Object jsGet(String name) {
            return switch (name) {
               case "readApprovedCase" -> (JavaInvokable) args -> approvedCaseView();
               case "readFeature" -> (JavaInvokable) args -> currentFeature();
               case "validateCandidate" -> (JavaInvokable) args -> validate(string(args, 0));
               case "saveCandidate" -> (JavaInvokable) args -> save(string(args, 0));
               default -> Terms.UNDEFINED;
            };
         }

         @Override
         public Collection<String> jsKeys() {
            return List.of("readApprovedCase", "readFeature", "validateCandidate",
               "saveCandidate");
         }
      };
      return Map.of("Api", api);
   }

   private Map<String, Object> approvedCaseView() {
      CanonicalCase testCase = context.testCase();
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("caseId", testCase.caseId());
      view.put("title", testCase.title());
      view.put("steps", testCase.steps());
      view.put("expectedResult", testCase.expectedResult());
      view.put("requirementCriteria", testCase.metadataStrings("requirementCriteria"));
      view.put("assertionPlan", testCase.metadataStrings("assertionPlan"));
      view.put("approvedCaseDigest", context.approvedCaseDigest());
      return view;
   }

   private String currentFeature() {
      Workspace workspace = context.workspace();
      String relative = featureRelative();
      java.nio.file.Path path = workspace.resolve(relative);
      if (!java.nio.file.Files.isRegularFile(path)) {
         return "";
      }
      try {
         return java.nio.file.Files.readString(path, StandardCharsets.UTF_8);
      } catch (java.io.IOException e) {
         throw new IllegalStateException("cannot read the current REST source: " + relative, e);
      }
   }

   private Map<String, Object> validate(String text) {
      String candidate = text == null ? "" : text;
      FeatureSource source = FeatureSource.of(candidate);
      TechnicalReviewResult review = reviewGate.review(context.testCase(), source);
      List<ValidationIssue> issues = new java.util.ArrayList<>(review.issues());
      issues.addAll(RestApiChannel.candidatePolicyIssues(context.testCase(),
         context.channelContext(), context.executionPolicy(), candidate));
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("passed", issues.isEmpty());
      value.put("sourceDigest", review.sourceDigest());
      value.put("apiTest", apiTestView(candidate));
      value.put("issues", issueViews(issues));
      return value;
   }

   private Map<String, Object> save(String text) {
      AuthoringResult result = new RestApiChannel().authorCandidate(context,
         text == null ? "" : text);
      AutomationManifest manifest = result.manifest();
      if (!AutomationManifest.IMPLEMENTED.equals(manifest.automationStatus())) {
         throw new IllegalArgumentException(
            "candidate REST source was not saved: " + manifest.limitations());
      }
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("path", manifest.scriptRef());
      value.put("sourceDigest", manifest.sourceDigest());
      value.put("automationStatus", manifest.automationStatus());
      value.put("technicalValidation", manifest.technicalValidation());
      value.put("limitations", manifest.limitations());
      return value;
   }

   private Map<String, Object> apiTestView(String candidate) {
      try {
         Object read = apiTest.readCandidate(featureRelative(),
            candidate.getBytes(StandardCharsets.UTF_8), Map.of());
         if (read instanceof Map<?, ?> map && map.get("error") instanceof String error) {
            return Map.of("readable", false, "error", error);
         }
         return Map.of("readable", true);
      } catch (RuntimeException e) {
         return Map.of("readable", false, "error", String.valueOf(e.getMessage()));
      }
   }

   private String featureRelative() {
      CanonicalCase testCase = context.testCase();
      if (!CASE_ID.matcher(testCase.caseId()).matches()) {
         throw new IllegalArgumentException(
            "the approved case id is not a safe stable id: " + testCase.caseId());
      }
      return RestApiChannel.FEATURE_DIRECTORY + "/" + testCase.caseId() + ".feature";
   }

   private static List<Map<String, Object>> issueViews(List<ValidationIssue> issues) {
      List<Map<String, Object>> views = new java.util.ArrayList<>();
      for (ValidationIssue issue : issues) {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("code", issue.code());
         value.put("message", issue.message());
         views.add(value);
      }
      return List.copyOf(views);
   }

   private static String string(Object[] args, int index) {
      return index < args.length && args[index] != null ? String.valueOf(args[index]) : null;
   }
}
