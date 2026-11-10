package io.karatelabs.ext.testflow.repair;

import com.sun.net.httpserver.HttpServer;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.automation.api.ApiTechnicalReviewGate;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.diagnosis.FailureClassification;
import io.karatelabs.ext.testflow.execution.RunFixtures;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Deterministic production-path repair fixtures.
 *
 * <p>The only network endpoint is a local loopback {@link HttpServer}; the controlled Web provider
 * from {@code WebFixtures} is used only if a Web completion test is added later. No external SUT,
 * model, tracker or database is contacted.</p>
 */
public final class RepairProductionFixtures {

   public static final String SCRIPT_REF = "automation/features/USR-001.feature";

   private RepairProductionFixtures() {
   }

   public static CaseApprovalRequest.ExecutionPolicy loopbackPolicy() {
      return new CaseApprovalRequest.ExecutionPolicy("staging", List.of("127.0.0.1"),
         List.of("http"), List.of(), List.of("qa"), List.of("secret://qa/user"), List.of(),
         List.of(), "none", 0, 2);
   }

   public static HttpServer server(AtomicInteger requests, String body) throws IOException {
      return server(requests, new java.util.concurrent.atomic.AtomicReference<>(body));
   }

   public static HttpServer server(AtomicInteger requests,
                                   java.util.concurrent.atomic.AtomicReference<String> body)
      throws IOException {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/api/users/USR-001", exchange -> {
         requests.incrementAndGet();
         byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
         exchange.getResponseHeaders().add("Content-Type", "application/json");
         exchange.sendResponseHeaders(200, bytes.length);
         exchange.getResponseBody().write(bytes);
         exchange.close();
      });
      return server;
   }

   public static String target(HttpServer server) {
      return "http://127.0.0.1:" + server.getAddress().getPort() + "/api/users/USR-001";
   }

   public static String greenBody() {
      return "{\"code\":0,\"id\":\"USR-001\",\"name\":\"alice\"}";
   }

   public static String redBody() {
      return "{\"code\":0,\"id\":\"USR-001\",\"name\":\"bob\"}";
   }

   public static RestSetup installRest(Path project, String target) {
      CanonicalCase testCase = restCaseFor(target);
      ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(project, testCase,
         loopbackPolicy());
      Workspace workspace = fixture.workspace();
      String evidenceRef = "automation/evidence/USR-001-authoring-evidence.json";
      String source = sourceFor(target);
      AutomationManifest manifest = RunFixtures.manifestForSource(testCase, SCRIPT_REF, source,
         List.of("USR-001-main"), testCase.metadataStrings("requirementCriteria"),
         RunFixtures.REST_ASSERTIONS, evidenceRef);
      workspace.replaceAtomic(SCRIPT_REF, source.getBytes(StandardCharsets.UTF_8));
      RunFixtures.writeEvidence(workspace, evidenceRef, RunFixtures.greenFor(manifest));
      new ApiTechnicalReviewGate().review(testCase, FeatureSource.of(source)).persist(workspace);
      return new RestSetup(workspace, manifest, testCase, source);
   }

   public static String sourceFor(String target) {
      return ApiFixtures.approvedFeature().text()
         .replace("@req=REQ-001/criterion-1 @req=REQ-001/criterion-2",
            "@req=REQ-001/criterion-1")
         .replace("    * method get\n    * url '/api/users/USR-001'\n",
            "    * url '" + target + "'\n    * method get\n");
   }

   /**
    * The restricted REST authoring shape has no non-expectation setup step, so the deterministic
    * accepted repair is an environment-reference comment that changes the saved bytes without
    * changing the approved method/path/request/assertion semantics.
    */
   public static String afterEnvironmentReference(String source) {
      return source + "# environment reference: staging\n";
   }

   public static RepairContext context(RestSetup setup) {
      return context(setup, setup.source());
   }

   public static RepairContext context(RestSetup setup, String beforeSource) {
      return new RepairContext(setup.testCase().caseId(), SCRIPT_REF,
         RepairContext.REST_API, "authoring", FailureClassification.AUTOMATION_DEFECT,
         List.of("USR-001-main"), RunFixtures.REST_ASSERTIONS,
         setup.testCase().metadataStrings("requirementCriteria"),
         AutomationManifest.caseDigest(setup.testCase()), Sha256.a(beforeSource
            .getBytes(StandardCharsets.UTF_8)), loopbackPolicy());
   }

   public static CanonicalCase restCaseFor(String target) {
      CanonicalCase base = ApiFixtures.approvedCase();
      String approvedRequest = "GET " + target;
      List<String> plan = new ArrayList<>();
      for (String item : base.metadataStrings("assertionPlan")) {
         if (ApiFixtures.CRITERION_2.equals(item)) {
            continue;
         }
         plan.add("GET /api/users/USR-001".equals(item) ? approvedRequest : item);
      }
      CanonicalCase changed = ApiFixtures.withTexts(base, base.expectedResult(),
         base.steps().replace("GET /api/users/USR-001", approvedRequest), plan);
      Map<String, Object> metadata = new LinkedHashMap<>(changed.metadata());
      metadata.put("requirementCriteria", List.of(ApiFixtures.CRITERION_1));
      metadata.put("assertionPlan", plan);
      return new CanonicalCase(changed.caseId(), changed.module(), changed.title(),
         changed.preconditions(), changed.steps(), changed.expectedResult(), changed.priority(),
         changed.executionResult(), changed.caseSet(), changed.gap(), metadata);
   }

   public record RestSetup(Workspace workspace, AutomationManifest manifest,
                           CanonicalCase testCase, String source) {
   }
}
