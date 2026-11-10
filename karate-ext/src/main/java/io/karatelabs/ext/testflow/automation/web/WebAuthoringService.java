package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.automation.AuthoringContext;
import io.karatelabs.ext.testflow.automation.AuthoringResult;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.ChannelContext;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.json.JsonMapper;

/**
 * Production post-T (AUTHORING) desktop Web authoring service.
 *
 * <p>It re-reads the persisted flow under the flow lock, requires the current T approval and
 * AUTHORING state, opens a channel-owned Robot/BotDriver session through
 * {@link WebDriverSessionProvider}, wires the restricted {@link WebAuthoringExtension} to that
 * channel, and authoring publishes deterministic checks through the approved-case-driven canonical
 * generator. It never enables generic {@code web}/{@code browser} bindings and never accepts a
 * caller-supplied driver session through {@link ChannelContext}.</p>
 */
public final class WebAuthoringService {

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private final Path projectRoot;
   private final WebDriverSessionProvider sessions;

   public WebAuthoringService(Path projectRoot) {
      this(projectRoot, WebDriverSessionProvider.robot());
   }

   WebAuthoringService(Path projectRoot, WebDriverSessionProvider sessions) {
      this.projectRoot = Objects.requireNonNull(projectRoot, "projectRoot")
         .toAbsolutePath().normalize();
      this.sessions = Objects.requireNonNull(sessions, "sessions");
   }

   public Summary author(String flowId) {
      Workspace workspace = Workspace.open(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> authorLocked(workspace, store, flowId));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("Web automation authoring failed", e);
      }
   }

   private Summary authorLocked(Workspace workspace, FlowStore store, String flowId) {
      if (store.load().state() != TestFlowState.AUTHORING) {
         throw new SecurityException("Web authoring requires the persisted post-T AUTHORING state");
      }
      ApprovalService approvals = new ApprovalService(projectRoot);
      ApprovalRecord approval = approvals.casesApproval(flowId);
      if (approval == null || !approvals.isCurrentCases(approval)) {
         throw new SecurityException("the persisted T approval is missing or stale");
      }
      Map<String, Object> record = readRecord(workspace, approval);
      List<String> selected = strings(record.get("selectedCaseIds"));
      CaseApprovalRequest.ExecutionPolicy policy = policy(asMap(record.get("executionPolicy")));
      List<CanonicalCase> cases = canonicalCases(workspace);
      List<AuthoringResult> results = new ArrayList<>();
      for (String caseId : selected) {
         CanonicalCase testCase = null;
         for (CanonicalCase value : cases) {
            if (caseId.equals(value.caseId())) {
               testCase = value;
               break;
            }
         }
         if (testCase == null) {
            throw new SecurityException(
               "the approved selection references a missing canonical case: " + caseId);
         }
         WebBrowserChannel router = new WebBrowserChannel();
         if (!router.supports(testCase)
            || !"yes".equals(normalize(testCase.metadataMap("automation").get("candidate")))) {
            continue;
         }
         AuthoringContext context = new AuthoringContext(workspace, approval, selected, policy,
            testCase, AutomationManifest.caseDigest(testCase), ChannelContext.empty());
         WebDriverSession session = null;
         try {
            session = sessions.open(projectRoot);
            if (session == null) {
               results.add(new WebBrowserChannel().author(context));
               continue;
            }
            WebBrowserChannel channel = new WebBrowserChannel(session);
            // Wire the restricted extension to the same channel-owned session/capture.
            WebAuthoringExtension extension = new WebAuthoringExtension(context, channel);
            try {
               results.add(extension.authorCanonical());
            } catch (WebBrowserChannel.WebBlocked blocked) {
               results.add(WebBrowserChannel.blocked(testCase, blocked.getMessage()));
            }
         } catch (RuntimeException e) {
            throw e;
         } finally {
            if (session != null) {
               session.close();
            }
         }
      }
      return new Summary(List.copyOf(results));
   }

   private Map<String, Object> readRecord(Workspace workspace, ApprovalRecord approval) {
      Path path = workspace.resolve("approvals/cases-" + approval.approvalId() + ".json");
      if (!Files.isRegularFile(path)) {
         throw new SecurityException("the persisted T approval record is missing");
      }
      try {
         Object parsed = Json.parseStrict(Files.readString(path));
         return asMap(parsed);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the T approval record", e);
      }
   }

   private List<CanonicalCase> canonicalCases(Workspace workspace) {
      Path path = workspace.resolve("design/canonical-cases.json");
      if (!Files.isRegularFile(path)) {
         throw new SecurityException("the persisted canonical cases are missing");
      }
      try {
         Object parsed = Json.parseStrict(Files.readString(path));
         return new CanonicalCaseValidator().read(MAPPER.valueToTree(parsed));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the persisted canonical cases", e);
      }
   }

   private static CaseApprovalRequest.ExecutionPolicy policy(Map<String, Object> map) {
      return new CaseApprovalRequest.ExecutionPolicy(
         text(map.get("targetEnvironment")),
         strings(map.get("allowedHosts")),
         strings(map.get("protocols")),
         strings(map.get("browsers")),
         strings(map.get("accountRoles")),
         strings(map.get("secretReferences")),
         strings(map.get("allowedWriteCaseIds")),
         strings(map.get("allowedCleanupCaseIds")),
         text(map.get("mockPolicy")),
         number(map.get("maxRetries")),
         number(map.get("maxRepairs")));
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
      return List.copyOf(copy);
   }

   private static String text(Object value) {
      return value instanceof String text ? text : "";
   }

   private static String normalize(Object value) {
      return text(value).trim().toLowerCase(Locale.ROOT);
   }

   private static int number(Object value) {
      return value instanceof Number number ? number.intValue() : 0;
   }

   public record Summary(List<AuthoringResult> results) {
      public Summary {
         results = List.copyOf(results);
      }

      public boolean anyBlocked() {
         return results.stream().anyMatch(result -> AuthoringResult.CANDIDATE_BLOCKED
            .equals(result.automationCandidate()));
      }
   }
}
