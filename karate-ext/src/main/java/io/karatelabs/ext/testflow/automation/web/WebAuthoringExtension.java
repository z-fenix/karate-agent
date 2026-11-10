package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.ext.agent.runtime.AgentExtension;
import io.karatelabs.ext.testflow.automation.AuthoringContext;
import io.karatelabs.ext.testflow.automation.AuthoringResult;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.js.JavaInvokable;
import io.karatelabs.js.SimpleObject;
import io.karatelabs.js.Terms;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Stage-specific desktop Web authoring extension.
 *
 * <p>It exposes only the approved case, the explicit live-DOM page evidence, deterministic
 * candidate diagnostics and a confined save. It never binds {@code Robot}/{@code bot},
 * {@code Harness}, shell, network, approvals or flow-state mutation. Static prototype markup cannot
 * be turned into executable proof here: the save path requires the same real DOM/locator and
 * clean-reset replay evidence as direct authoring.</p>
 */
public final class WebAuthoringExtension implements AgentExtension {

   private final AuthoringContext context;

   public WebAuthoringExtension(AuthoringContext context) {
      this.context = Objects.requireNonNull(context, "context");
   }

   @Override
   public String promptFragment() {
      return "Author deterministic desktop Web checks only through Web.*. The approved canonical "
         + "case is the only source of business expectations; the captured live DOM supplies real "
         + "navigation and stable locators. Static prototype images or markup are NOT executable "
         + "proof and must never be substituted for a Web test. Never invent a recording id: only "
         + "a current replayable recording bound to the approved case may use Harness.author. A "
         + "click, Robot.step or locator alone is not an assertion: every approved assertion needs "
         + "an executed match with expected/actual evidence. Saved checks are plain checks/*.js "
         + "using only bot, Robot.step, match and bot.screenshot; keep every browser target within "
         + "the approved execution policy. Authoring leaves the manifest implemented/not-validated "
         + "and never writes the business execution result. Desktop CDP/W3C only; no Appium or "
         + "native mobile. Do not use Harness, Robot.create, shell or network tools.";
   }

   @Override
   public Map<String, Object> bindings() {
      SimpleObject web = new SimpleObject() {
         @Override
         public Object jsGet(String name) {
            return switch (name) {
               case "readApprovedCase" -> (JavaInvokable) args -> approvedCaseView();
               case "readPageEvidence" -> (JavaInvokable) args -> pageEvidenceView();
               case "validateCandidate" -> (JavaInvokable) args -> validate(string(args, 0));
               case "saveCandidate" -> (JavaInvokable) args -> save(string(args, 0));
               default -> Terms.UNDEFINED;
            };
         }

         @Override
         public Collection<String> jsKeys() {
            return List.of("readApprovedCase", "readPageEvidence", "validateCandidate",
               "saveCandidate");
         }
      };
      return Map.of("Web", web);
   }

   private Map<String, Object> approvedCaseView() {
      CanonicalCase testCase = context.testCase();
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("caseId", testCase.caseId());
      view.put("title", testCase.title());
      view.put("target", testCase.metadataText("target"));
      view.put("assertionPlan", testCase.metadataStrings("assertionPlan"));
      view.put("requirementCriteria", testCase.metadataStrings("requirementCriteria"));
      view.put("approvedCaseDigest", context.approvedCaseDigest());
      return view;
   }

   private Map<String, Object> pageEvidenceView() {
      Object value = context.channelContext().protocolAssets()
         .get(WebBrowserChannel.PAGE_EVIDENCE_ASSET);
      return value instanceof Map<?, ?> map ? cast(map) : Map.of();
   }

   private Map<String, Object> validate(String text) {
      String candidate = text == null ? "" : text;
      List<ValidationIssue> issues = new WebBrowserChannel().candidateIssues(context, candidate);
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("passed", issues.isEmpty());
      value.put("sourceDigest", io.karatelabs.ext.common.Sha256
         .a(candidate.getBytes(StandardCharsets.UTF_8)));
      value.put("issues", issueViews(issues));
      return value;
   }

   private Map<String, Object> save(String text) {
      AuthoringResult result = new WebBrowserChannel().authorCandidate(context,
         text == null ? "" : text);
      AutomationManifest manifest = result.manifest();
      if (!AutomationManifest.IMPLEMENTED.equals(manifest.automationStatus())) {
         throw new IllegalArgumentException(
            "candidate Web source was not saved: " + manifest.limitations());
      }
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("path", manifest.scriptRef());
      value.put("sourceDigest", manifest.sourceDigest());
      value.put("automationStatus", manifest.automationStatus());
      value.put("technicalValidation", manifest.technicalValidation());
      value.put("limitations", manifest.limitations());
      return value;
   }

   private static List<Map<String, Object>> issueViews(List<ValidationIssue> issues) {
      List<Map<String, Object>> views = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("code", issue.code());
         value.put("message", issue.message());
         views.add(value);
      }
      return List.copyOf(views);
   }

   private static Map<String, Object> cast(Map<?, ?> map) {
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, value) -> copy.put(String.valueOf(key), value));
      return Map.copyOf(copy);
   }

   private static String string(Object[] args, int index) {
      return index < args.length && args[index] != null ? String.valueOf(args[index]) : null;
   }
}
