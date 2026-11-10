package io.karatelabs.ext.max.jsapi;

import io.karatelabs.ext.agent.harness.AgentHarness;
import io.karatelabs.ext.agent.llm.LlmClient;
import io.karatelabs.ext.agent.llm.LlmProvider;
import io.karatelabs.ext.agent.llm.SecretRedactor;
import io.karatelabs.ext.common.jsapi.JsApi;
import io.karatelabs.ext.common.jsapi.JsDispatch;
import io.karatelabs.ext.testflow.StartRequest;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.clarification.ResolutionRequest;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalRequest;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.stage.TestFlowStageRunner;
import io.karatelabs.js.JavaInvokable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * External JavaScript control surface for the built-in end-to-end QA test flow.
 *
 * <p>This namespace exposes only the implemented verbs ({@code start}, {@code status},
 * {@code resolve}, {@code approve}, {@code resume}) over the same {@link TestFlowService} the CLI
 * uses. It is a control surface, not a stage capability: a restricted stage run has no binding for
 * it. Human approval requires an explicit external actor, origin and expected digest; document or
 * model text can never supply or imply an approval.</p>
 *
 * <p>Later plans add {@code revise}, {@code review}, {@code analyze} and {@code export}. Those
 * verbs are deliberately absent here rather than returning fake success.</p>
 */
public final class TestFlow extends JsDispatch {

   private static final SecretRedactor SECRETS = new SecretRedactor(Map::of);
   private static final Pattern ASSIGNED_SECRET = Pattern.compile(
      "(?i)(\\b(?:token|password|passwd|secret|api[_-]?key)\\s*=\\s*)[^\\s&,;]+");

   private final TestFlowService fixedService;
   private final java.util.function.Supplier<TestFlowService> serviceSupplier;
   private volatile TestFlowService lazyService;

   public TestFlow(TestFlowService service) {
      this.fixedService = Objects.requireNonNull(service, "service");
      this.serviceSupplier = null;
      fn("start", (JavaInvokable) args -> start(JsApi.arg(args, 0)));
      fn("status", (JavaInvokable) args -> status(JsApi.str(args, 0)));
      fn("resolve", (JavaInvokable) args -> resolve(JsApi.str(args, 0), JsApi.arg(args, 1)));
      fn("approve", (JavaInvokable) args -> approve(JsApi.str(args, 0), JsApi.arg(args, 1)));
      fn("resume", (JavaInvokable) args -> resume(JsApi.str(args, 0)));
   }

   /**
    * Namespace form that builds the production service on first use. Merely registering the
    * namespace never requires an existing flow workspace or an API key.
    */
   public TestFlow(Path projectRoot) {
      this.fixedService = null;
      Path root = Objects.requireNonNull(projectRoot, "projectRoot");
      this.serviceSupplier = () -> service(root);
      fn("start", (JavaInvokable) args -> start(JsApi.arg(args, 0)));
      fn("status", (JavaInvokable) args -> status(JsApi.str(args, 0)));
      fn("resolve", (JavaInvokable) args -> resolve(JsApi.str(args, 0), JsApi.arg(args, 1)));
      fn("approve", (JavaInvokable) args -> approve(JsApi.str(args, 0), JsApi.arg(args, 1)));
      fn("resume", (JavaInvokable) args -> resume(JsApi.str(args, 0)));
   }

   private TestFlowService serviceInstance() {
      TestFlowService current = fixedService;
      if (current != null) {
         return current;
      }
      current = lazyService;
      if (current == null) {
         synchronized (this) {
            if (lazyService == null) {
               lazyService = Objects.requireNonNull(serviceSupplier.get(), "test flow service");
            }
            current = lazyService;
         }
      }
      return current;
   }

   /**
    * Production wiring shared with the CLI and the serve/MCP profile. The provider client is built
    * with the existing harness construction path on first stage use, so merely exposing the
    * namespace does not require an API key.
    */
   public static TestFlowService service(Path projectRoot) {
      return service(projectRoot, null, null, System::getenv);
   }

   public static TestFlowService service(Path projectRoot, String model, LlmProvider provider,
                                         Function<String, String> env) {
      return new TestFlowService(projectRoot,
         new TestFlowStageRunner(productionClient(model, provider, env)));
   }

   /**
    * A real provider client built through {@link AgentHarness}'s existing model/provider
    * resolution, with the API key read from the supplied environment. It makes no network call
    * until a stage actually sends a request.
    */
   static LlmClient productionClient(String model, LlmProvider provider,
                                     Function<String, String> env) {
      return new LazyLlmClient(model, provider, env);
   }

   public static String redact(String value) {
      if (value == null || value.isBlank()) {
         return "unknown error";
      }
      String masked = SECRETS.apply(value);
      return ASSIGNED_SECRET.matcher(masked).replaceAll("$1‹masked›");
   }

   private Map<String, Object> start(Object options) {
      Map<String, Object> values = map(options);
      if (values == null) {
         return missing("TestFlow.start({flowId?, documents: [...], auxiliaryInputs?: [...]}) needs "
            + "an explicit options object; an empty documents list waits for input and never "
            + "selects a sample document");
      }
      try {
         StartRequest request = new StartRequest(string(values, "flowId"),
            paths(values, "documents"), paths(values, "auxiliaryInputs"), null);
         return statusMap(serviceInstance().start(request));
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> status(String flowId) {
      try {
         return statusMap(serviceInstance().status(flowId));
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> resolve(String flowId, Object options) {
      Map<String, Object> values = map(options);
      if (values == null) {
         return missing("TestFlow.resolve(flowId, {action, questionId?, productAnswer?, basis?, "
            + "actor, ...}) needs an explicit resolution object");
      }
      try {
         return statusMap(serviceInstance().resolve(flowId, resolution(values)));
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> approve(String flowId, Object options) {
      Map<String, Object> values = map(options);
      if (values == null) {
         return missing("TestFlow.approve(flowId, {actor, origin, expectedDigest, "
            + "acceptedRiskIds?, acceptedExclusionIds?, comments?}) requires an explicit external "
            + "approval object; approval is never inferred from model or document text");
      }
      try {
         ApprovalRequest request = new ApprovalRequest(
            require(values, "actor"),
            require(values, "origin"),
            require(values, "expectedDigest"),
            strings(values, "acceptedRiskIds"),
            strings(values, "acceptedExclusionIds"),
            string(values, "comments"));
         ApprovalRecord record = serviceInstance().approvals().approveRequirements(flowId, request);
         Map<String, Object> result = new LinkedHashMap<>();
         result.put("approval", approvalMap(record));
         result.put("status", statusMap(serviceInstance().status(flowId)));
         return result;
      } catch (ApprovalRequiredException e) {
         return error(409, "APPROVAL_REQUIRED", e);
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> resume(String flowId) {
      try {
         return statusMap(serviceInstance().resume(flowId));
      } catch (ApprovalRequiredException e) {
         return error(409, "APPROVAL_REQUIRED", e);
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private static ResolutionRequest resolution(Map<String, Object> values) {
      String action = require(values, "action").trim().toUpperCase(Locale.ROOT);
      return switch (action) {
         case "ANSWER" -> ResolutionRequest.answer(require(values, "questionId"),
            require(values, "productAnswer"), require(values, "actor"));
         case "CONFIRM" -> ResolutionRequest.confirm(require(values, "questionId"),
            stringOrEmpty(values, "productAnswer"), require(values, "basis"),
            require(values, "actor"));
         case "FOLLOW_UP" -> ResolutionRequest.followUp(require(values, "category"),
            require(values, "question"), require(values, "impactScope"),
            require(values, "priority"), require(values, "actor"));
         default -> throw new IllegalArgumentException(
            "resolve action must be ANSWER, CONFIRM or FOLLOW_UP, not " + action);
      };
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

   private static Map<String, Object> missing(String message) {
      Map<String, Object> error = new LinkedHashMap<>();
      error.put("error", message);
      error.put("code", "BAD_REQUEST");
      error.put("status", 400);
      return error;
   }

   private static Map<String, Object> error(RuntimeException exception) {
      if (exception instanceof IllegalArgumentException) {
         return error(400, "BAD_REQUEST", exception);
      }
      if (exception instanceof SecurityException) {
         return error(403, "FORBIDDEN", exception);
      }
      return error(500, "ERROR", exception);
   }

   private static Map<String, Object> error(int httpStatus, String code, Throwable throwable) {
      Map<String, Object> error = new LinkedHashMap<>();
      error.put("error", redact(message(throwable)));
      error.put("code", code);
      error.put("status", httpStatus);
      return error;
   }

   private static Map<String, Object> map(Object value) {
      if (!(value instanceof Map<?, ?> raw)) {
         return null;
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      raw.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }

   private static String string(Map<String, Object> values, String key) {
      Object value = values.get(key);
      return value instanceof String text ? text : null;
   }

   private static String stringOrEmpty(Map<String, Object> values, String key) {
      String value = string(values, key);
      return value == null ? "" : value;
   }

   private static String require(Map<String, Object> values, String key) {
      String value = string(values, key);
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(key + " is required and must not be blank");
      }
      return value;
   }

   private static List<String> strings(Map<String, Object> values, String key) {
      Object value = values.get(key);
      if (value == null) {
         return List.of();
      }
      if (!(value instanceof List<?> list)) {
         throw new IllegalArgumentException(key + " must be an array of strings");
      }
      List<String> strings = new ArrayList<>(list.size());
      for (Object element : list) {
         if (!(element instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException(key + " must not contain blank values");
         }
         strings.add(text);
      }
      return strings;
   }

   private static List<Path> paths(Map<String, Object> values, String key) {
      List<String> strings = strings(values, key);
      List<Path> paths = new ArrayList<>(strings.size());
      for (String value : strings) {
         paths.add(Path.of(value));
      }
      return paths;
   }

   private static String message(Throwable throwable) {
      String message = throwable == null ? null : throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable == null ? "unknown error" : throwable.getClass().getSimpleName()
         : message;
   }

   /**
    * Builds the real provider client with the same model/provider resolution the harness uses.
    * Construction is side-effect free; the first stage request performs the network call.
    */
   private static final class LazyLlmClient implements LlmClient {
      private final String model;
      private final LlmProvider provider;
      private final Function<String, String> env;
      private volatile LlmClient delegate;

      private LazyLlmClient(String model, LlmProvider provider, Function<String, String> env) {
         Objects.requireNonNull(env, "env");
         this.model = model;
         this.provider = provider;
         this.env = env;
      }

      private LlmClient delegate() {
         LlmClient current = delegate;
         if (current != null) {
            return current;
         }
         synchronized (this) {
            if (delegate == null) {
               delegate = build();
            }
            return delegate;
         }
      }

      private LlmClient build() {
         Object[] resolved = AgentHarness.b(model, provider, env);
         LlmProvider actual = (LlmProvider) resolved[0];
         String apiKey = env.apply(actual.getEnvVar());
         var builder = AgentHarness.a(model, provider, env)
            .stopSequences(List.of("\n```\n"))
            .extraTokenHeadroom(24576);
         if (apiKey != null && !apiKey.isBlank()) {
            builder.apiKey(apiKey);
         }
         return builder.build();
      }

      @Override
      public io.karatelabs.ext.agent.llm.LlmResponse a(
         List<io.karatelabs.ext.agent.llm.LlmMessage> messages, String systemPrompt,
         java.util.function.Consumer<String> chunks) {
         return delegate().a(messages, systemPrompt, chunks);
      }

      @Override
      public LlmProvider a() {
         return delegate().a();
      }

      @Override
      public String b() {
         return delegate().b();
      }

      @Override
      public void c() {
         delegate().c();
      }

      @Override
      public void close() throws Exception {
         LlmClient current = delegate;
         if (current != null) {
            current.close();
         }
      }
   }
}
