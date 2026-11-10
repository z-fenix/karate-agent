package io.karatelabs.ext.max;

import io.karatelabs.common.Json;
import io.karatelabs.ext.agent.llm.LlmProvider;
import io.karatelabs.ext.max.jsapi.TestFlow;
import io.karatelabs.ext.testflow.StartRequest;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.clarification.ResolutionRequest;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalRequest;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.TestFlowState;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Function;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * {@code karate test-flow} — the shared CLI control surface for the built-in QA test flow.
 *
 * <p>The command exposes only the implemented operations ({@code start}, {@code status},
 * {@code resolve}, {@code approve}, {@code resume}) over the same {@link TestFlowService} the
 * JavaScript namespace uses. Approval binds explicit external values into the approval service;
 * nothing is inferred from model or document text. Later plans add {@code revise}, {@code review},
 * {@code analyze} and {@code export}.</p>
 */
@Command(
   name = "test-flow",
   mixinStandardHelpOptions = true,
   description = {"Drive the built-in end-to-end QA test flow: start|status|resolve|approve|resume"}
)
public class TestFlowCommand implements Callable<Integer> {

   static final int EXIT_OK = 0;
   static final int EXIT_ERROR = 1;
   static final int EXIT_USAGE = 2;
   static final int EXIT_BLOCKED = 3;
   static final int EXIT_APPROVAL_REQUIRED = 4;

   @Parameters(
      index = "0",
      arity = "1",
      description = {"operation: start, status, resolve, approve or resume"}
   )
   String operation;

   @Parameters(
      index = "1",
      arity = "0..1",
      description = {"the test flow id (required except when start creates a new flow)"}
   )
   String flowId;

   @Option(names = {"--root"}, description = {"Project root (default: ${DEFAULT-VALUE})"})
   String root = ".";

   @Option(names = {"--document"}, split = ",",
      description = {"Explicit Markdown product document(s); no sample is ever selected"})
   List<String> documents = List.of();

   @Option(names = {"--auxiliary"}, split = ",",
      description = {"Explicit auxiliary input(s) for intake"})
   List<String> auxiliaryInputs = List.of();

   @Option(names = {"--model"},
      description = {"Model for the controlled clarification stage (default: provider/model env)"})
   String model;

   @Option(names = {"--provider"},
      description = {"LLM provider: anthropic, openai, openrouter or ollama (default: env auto)"})
   String provider;

   @Option(names = {"--actor"}, description = {"External human approver identity"})
   String actor;

   @Option(names = {"--origin"}, description = {"External approval origin, e.g. cli or ui"})
   String origin;

   @Option(names = {"--expected-digest"},
      description = {"The exact requirements digest the human reviewed"})
   String digest;

   @Option(names = {"--accept-risk"}, split = ",",
      description = {"P1/P2 question id(s) the human explicitly accepted"})
   List<String> acceptedRiskIds = List.of();

   @Option(names = {"--accept-exclusion"}, split = ",",
      description = {"Scope exclusion and evidence-gap id(s) the human explicitly accepted"})
   List<String> acceptedExclusionIds = List.of();

   @Option(names = {"--comments"}, description = {"Audit comments for the approval record"})
   String comments;

   @Option(names = {"--action"}, description = {"resolve action: ANSWER, CONFIRM or FOLLOW_UP"})
   String action;

   @Option(names = {"--question-id"}, description = {"Question id for ANSWER/CONFIRM"})
   String questionId;

   @Option(names = {"--product-answer"}, description = {"Raw product answer"})
   String productAnswer;

   @Option(names = {"--basis"}, description = {"Confirmation basis for CONFIRM"})
   String basis;

   @Option(names = {"--category"}, description = {"Follow-up category"})
   String category;

   @Option(names = {"--question-text"}, description = {"Follow-up question text"})
   String questionText;

   @Option(names = {"--impact-scope"}, description = {"Follow-up impact scope"})
   String impactScope;

   @Option(names = {"--priority"}, description = {"Follow-up priority: P0, P1 or P2"})
   String priority;

   PrintStream out = System.out;
   PrintStream err = System.err;
   Function<String, String> env = System::getenv;
   Function<Path, TestFlowService> serviceFactory;

   @Override
   public Integer call() {
      return run();
   }

   int run() {
      try {
         TestFlowService service = service();
         String op = operation == null ? "" : operation.trim().toLowerCase(Locale.ROOT);
         return switch (op) {
            case "start" -> start(service);
            case "status" -> status(service);
            case "resolve" -> resolve(service);
            case "approve" -> approve(service);
            case "resume" -> resume(service);
            default -> usage("unknown test-flow operation '" + operation
               + "'; expected start, status, resolve, approve or resume");
         };
      } catch (ApprovalRequiredException e) {
         return failure(EXIT_APPROVAL_REQUIRED, 409, "APPROVAL_REQUIRED", e);
      } catch (IllegalArgumentException e) {
         return failure(EXIT_USAGE, 400, "BAD_REQUEST", e);
      } catch (SecurityException e) {
         return failure(EXIT_USAGE, 403, "FORBIDDEN", e);
      } catch (RuntimeException e) {
         return failure(EXIT_ERROR, 500, "ERROR", e);
      }
   }

   private int start(TestFlowService service) {
      StartRequest request = new StartRequest(blankToNull(flowId), paths(documents),
         paths(auxiliaryInputs), null);
      return emit(service.start(request));
   }

   private int status(TestFlowService service) {
      requireFlowId("status");
      return emit(service.status(flowId));
   }

   private int resolve(TestFlowService service) throws ApprovalRequiredException {
      requireFlowId("resolve");
      return emit(service.resolve(flowId, resolution()));
   }

   private int approve(TestFlowService service) throws ApprovalRequiredException {
      requireFlowId("approve");
      String actorValue = required("actor", actor);
      String originValue = required("origin", origin);
      String digestValue = required("expectedDigest", digest);
      ApprovalRequest request = new ApprovalRequest(actorValue, originValue, digestValue,
         safe(acceptedRiskIds), safe(acceptedExclusionIds), comments);
      ApprovalRecord approval = service.approvals().approveRequirements(flowId, request);

      Map<String, Object> result = new LinkedHashMap<>();
      result.put("approval", approvalMap(approval));
      result.put("status", statusMap(service.status(flowId)));
      print(result);
      return EXIT_OK;
   }

   private int resume(TestFlowService service) throws ApprovalRequiredException {
      requireFlowId("resume");
      return emit(service.resume(flowId));
   }

   private int emit(TestFlowService.Status status) {
      print(statusMap(status));
      return status.state() == TestFlowState.BLOCKED ? EXIT_BLOCKED : EXIT_OK;
   }

   private TestFlowService service() {
      Path projectRoot = Path.of(root).toAbsolutePath().normalize();
      if (serviceFactory != null) {
         return serviceFactory.apply(projectRoot);
      }
      return TestFlow.service(projectRoot, model, provider(), env);
   }

   private LlmProvider provider() {
      if (provider == null || provider.isBlank()) {
         return null;
      }
      try {
         return LlmProvider.valueOf(provider.trim().toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException e) {
         throw new IllegalArgumentException("unknown LLM provider '" + provider
            + "'; expected anthropic, openai, openrouter or ollama");
      }
   }

   private ResolutionRequest resolution() {
      String actionValue = required("action", action).trim().toUpperCase(Locale.ROOT);
      String actorValue = required("actor", actor);
      return switch (actionValue) {
         case "ANSWER" -> ResolutionRequest.answer(required("questionId", questionId),
            required("productAnswer", productAnswer), actorValue);
         case "CONFIRM" -> ResolutionRequest.confirm(required("questionId", questionId),
            productAnswer == null ? "" : productAnswer, required("basis", basis), actorValue);
         case "FOLLOW_UP" -> ResolutionRequest.followUp(required("category", category),
            required("question", questionText), required("impactScope", impactScope),
            required("priority", priority), actorValue);
         default -> throw new IllegalArgumentException(
            "resolve action must be ANSWER, CONFIRM or FOLLOW_UP, not " + actionValue);
      };
   }

   private void requireFlowId(String op) {
      if (flowId == null || flowId.isBlank()) {
         throw new IllegalArgumentException("flowId is required for test-flow " + op);
      }
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " is required");
      }
      return value;
   }

   private static String blankToNull(String value) {
      return value == null || value.isBlank() ? null : value;
   }

   private static List<String> safe(List<String> values) {
      return values == null ? List.of() : values;
   }

   private static List<Path> paths(List<String> values) {
      List<String> safe = safe(values);
      List<Path> paths = new ArrayList<>(safe.size());
      for (String value : safe) {
         if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("document path must not be blank");
         }
         paths.add(Path.of(value));
      }
      return paths;
   }

   private static Map<String, Object> statusMap(TestFlowService.Status status) {
      Map<String, Object> values = new LinkedHashMap<>();
      values.put("flowId", status.flowId());
      values.put("state", status.state().name());
      values.put("version", status.version());
      values.put("requirementsDigest", status.requirementsDigest());
      values.put("requirementsApprovalCurrent", status.requirementsApprovalCurrent());
      values.put("requirementsApprovalId", status.requirementsApprovalId());
      values.put("blockers", status.blockers());
      values.put("pendingInput", status.pendingInput());
      return values;
   }

   private static Map<String, Object> approvalMap(ApprovalRecord approval) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("approvalId", approval.approvalId());
      value.put("kind", approval.kind());
      value.put("actor", approval.actor());
      value.put("origin", approval.origin());
      value.put("approvedAt", approval.approvedAt());
      value.put("digest", approval.digest());
      Map<String, Object> snapshot = new LinkedHashMap<>();
      snapshot.put("path", approval.snapshot().path());
      snapshot.put("sha256", approval.snapshot().sha256());
      snapshot.put("size", approval.snapshot().size());
      value.put("snapshot", snapshot);
      return value;
   }

   private void print(Map<String, Object> value) {
      out.println(Json.of(value).toStringPretty());
   }

   private int usage(String message) {
      return failure(EXIT_USAGE, 400, "BAD_REQUEST", new IllegalArgumentException(message));
   }

   private int failure(int exitCode, int httpStatus, String code, Throwable throwable) {
      Map<String, Object> error = new LinkedHashMap<>();
      error.put("error", TestFlow.redact(message(throwable)));
      error.put("code", code);
      error.put("status", httpStatus);
      err.println(Json.of(error).toStringPretty());
      return exitCode;
   }

   private static String message(Throwable throwable) {
      String message = throwable == null ? null : throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable == null ? "unknown error" : throwable.getClass().getSimpleName()
         : message;
   }
}
