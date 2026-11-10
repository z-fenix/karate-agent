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
 * <p>It exposes only the approved case, the channel-captured live-DOM page evidence,
 * deterministic candidate diagnostics and a confined save. It never binds
 * {@code Robot}/{@code bot}, {@code Harness}, shell, network, approvals or flow-state mutation.
 * The page is captured once by the channel and the exact same source/evidence is reused for review
 * and publication.</p>
 */
public final class WebAuthoringExtension implements AgentExtension {

   private final AuthoringContext context;
   private final WebBrowserChannel channel;
   private WebBrowserChannel.Prepared prepared;
   private String blocked = "";

   public WebAuthoringExtension(AuthoringContext context) {
      this(context, new WebBrowserChannel());
   }

   public WebAuthoringExtension(AuthoringContext context, WebBrowserChannel channel) {
      this.context = Objects.requireNonNull(context, "context");
      this.channel = Objects.requireNonNull(channel, "channel");
   }

   @Override
   public String promptFragment() {
      return "Author deterministic desktop Web checks only through Web.*. The approved canonical "
         + "case is the only source of business expectations; the captured live DOM supplies real "
         + "navigation and stable locators. Static prototype images or markup are NOT executable "
         + "proof and must never be substituted for a Web test. Never invent a recording id: only "
         + "a current replayable recording bound to the approved flow/case/digest may drive the "
         + "approved canonical generator. A click, Robot.step or locator alone is not an assertion: "
         + "every approved assertion needs an executed match with expected/actual evidence. Saved "
         + "checks are plain checks/*.js using only bot, Robot.step, match and bot.screenshot; keep "
         + "every browser target within the approved execution policy. Authoring leaves the "
         + "manifest implemented/not-validated and never writes the business execution result. "
         + "Desktop CDP/W3C only; no Appium or native mobile. Do not use Harness, Robot.create, "
         + "shell or network tools.";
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

   private synchronized WebBrowserChannel.Prepared prepared() {
      if (prepared == null && blocked.isEmpty()) {
         try {
            prepared = channel.prepare(context);
         } catch (WebBrowserChannel.WebBlocked e) {
            blocked = e.getMessage();
         } catch (SecurityException e) {
            blocked = e.getMessage();
         }
      }
      if (prepared == null) {
         throw new WebBrowserChannel.WebBlocked(blocked.isEmpty()
            ? "web.capture.unavailable: no real desktop driver capture is available" : blocked);
      }
      return prepared;
   }

   /** Captures once and publishes the exact approved-case-driven canonical source. */
   AuthoringResult authorCanonical() {
      WebBrowserChannel.Prepared capture = prepared();
      String canonical = channel.renderCanonical(context.testCase(), capture.page(),
         capture.assertions());
      return channel.publish(context, capture, canonical, false, "");
   }

   /**
    * Recording-backed publication for the exact approved case. The validated recording plan is
    * replayed through the channel-owned driver and must pass every canonical/driver control before
    * the recording-origin evidence is published.
    */
   AuthoringResult authorRecording(String recordingRunId) {
      Map<String, Object> assets = new LinkedHashMap<>(context.channelContext().protocolAssets());
      assets.put(WebBrowserChannel.RECORDING_ASSET, recordingRunId);
      AuthoringContext recording = new AuthoringContext(context.workspace(), context.approval(),
         context.selectedCaseIds(), context.executionPolicy(), context.testCase(),
         context.approvedCaseDigest(),
         io.karatelabs.ext.testflow.automation.ChannelContext.of(assets, Map.of(), java.util.Set.of(),
            List.of()));
      return channel.author(recording);
   }

   private Map<String, Object> pageEvidenceView() {
      WebBrowserChannel.Prepared capture;
      try {
         capture = prepared();
      } catch (RuntimeException e) {
         return Map.of();
      }
      WebBrowserChannel.PageEvidence page = capture.page();
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("captureRunId", page.captureRunId());
      view.put("url", page.url());
      view.put("provider", page.provider());
      view.put("title", page.title());
      view.put("locators", page.locators());
      view.put("texts", page.texts());
      view.put("navigationReached", page.navigationReached());
      return view;
   }

   private Map<String, Object> validate(String text) {
      String candidate = text == null ? "" : text;
      List<ValidationIssue> issues = new ArrayList<>();
      try {
         WebBrowserChannel.Prepared capture = prepared();
         issues.addAll(channel.candidateIssues(context, capture, candidate));
      } catch (WebBrowserChannel.WebBlocked e) {
         issues.add(ValidationIssue.of("web.candidate.blocked", e.getMessage()));
      } catch (SecurityException e) {
         issues.add(ValidationIssue.of("web.candidate.unauthorized", e.getMessage()));
      }
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("passed", issues.isEmpty());
      value.put("sourceDigest", io.karatelabs.ext.common.Sha256
         .a(candidate.getBytes(StandardCharsets.UTF_8)));
      value.put("issues", issueViews(issues));
      return value;
   }

   private Map<String, Object> save(String text) {
      WebBrowserChannel.Prepared capture = prepared();
      AuthoringResult result = channel.publish(context, capture, text == null ? "" : text,
         false, "");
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

   private static String string(Object[] args, int index) {
      return index < args.length && args[index] != null ? String.valueOf(args[index]) : null;
   }
}
