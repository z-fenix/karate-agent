package io.karatelabs.ext.testflow.stage;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.karatelabs.ext.testflow.stage.SkillRoutingFixtures.*;

public class TestFlowSkillRouterTest {
   @Test public void original24SkillsRemainAndSixNewSkillsAreRouted() {
      Set<?> catalog = (Set<?>) call(create("SkillResourceRepository"), "catalogNames");
      assertTrue(catalog.containsAll(ORIGINAL));
      assertTrue(catalog.containsAll(QA));
      assertEquals(30, catalog.size());
      Map<?, ?> plans = (Map<?, ?>) call(create("TestFlowSkillRouter"), "routesForAllCatalogEntries");
      assertEquals(catalog, plans.keySet());
      plans.forEach((id, plan) -> {
         List<?> entries = (List<?>) call(plan, "entries");
         assertFalse(id.toString(), entries.isEmpty());
         for (Object entry : entries) {
            assertEquals(id, call(entry, "skillId"));
            assertFalse(((List<?>) call(entry, "activationEvidence")).isEmpty());
            assertFalse(((List<?>) call(entry, "requiredInputs")).isEmpty());
            assertFalse(((List<?>) call(entry, "outputs")).isEmpty());
         }
      });
   }
   @Test public void documentOnlyWebDoesNotRouteToRecordingOrMarkup() {
      Plan plan = route(markdownPrototypeWithoutRecording());
      assertTrue(plan.at("requirements", "CLARIFYING"));
      assertTrue(plan.at("api", "AUTHORING"));
      assertEquals("AUTHORING", plan.directWeb());
      assertFalse(plan.includes("web-browser"));
      assertFalse(plan.includes("record-to-check"));
      assertFalse(plan.includes("record-to-api"));
      assertEquals("not-web-test-authoring", plan.exclusion("markup"));
      assertFalse(plan.includes("app-authoring"));
      assertTrue(route("web", "playground-sut").includes("app-authoring"));
      assertFalse(route("playground-sut").includes("app-authoring"));
   }
   @Test public void trunkStagesKeepBothReviewsAndCoverageOrder() {
      Plan plan = route("rest", "web");
      for (String[] row : List.of(new String[]{"requirements", "CLARIFYING"},
         new String[]{"requirements", "READINESS"}, new String[]{"api", "AUTHORING"},
         new String[]{"assertions", "DESIGNING"}, new String[]{"assertions", "TECHNICAL_REVIEW"},
         new String[]{"review", "AUDITING"}, new String[]{"review", "TECHNICAL_REVIEW"},
         new String[]{"coverage", "DRY_RUN"}, new String[]{"coverage", "POST_RUN"},
         new String[]{"launch", "RUNNING"})) assertTrue(String.join("/", row), plan.at(row[0], row[1]));
      List<String> stages = plan.entries().stream().filter(e -> call(e, "reason") == null)
         .map(e -> (String) call(e, "stage")).toList();
      assertTrue(stages.indexOf("AUDITING") < stages.indexOf("AUTHORING"));
      assertTrue(stages.indexOf("AUTHORING") < stages.indexOf("TECHNICAL_REVIEW"));
      assertTrue(stages.indexOf("DRY_RUN") < stages.indexOf("RUNNING"));
      assertTrue(stages.indexOf("RUNNING") < stages.indexOf("POST_RUN"));
   }
   @Test public void initializationIsConditionalAndExclusive() {
      assertFalse(route().includes("cli"));
      assertFalse(route().includes("getting-started"));
      assertTrue(route("initialize", "java-project").at("getting-started", "INITIALIZING"));
      assertFalse(route("initialize", "java-project").includes("cli"));
      assertTrue(route("initialize", "standalone").at("cli", "INITIALIZING"));
      assertFalse(route("initialize", "java-project", "standalone").includes("getting-started"));
   }
   @Test public void conditionalBoundariesRequireEveryApplicablePredicate() {
      for (String[] row : List.of(
         new String[]{"mock", "mock-authorized"}, new String[]{"migration", "existing-tests"},
         new String[]{"rule-authoring", "approved-oracle"}, new String[]{"rating-setup", "insurance-sources"},
         new String[]{"twin-authoring", "state-model"}, new String[]{"link", "runnable-suite", "missing-req-links"},
         new String[]{"record-to-check", "web", "manual-recording"},
         new String[]{"record-to-api", "manual-recording", "api-traffic"},
         new String[]{"api-governance", "openapi", "governance-in-scope"},
         new String[]{"scaffold-from-openapi", "openapi", "greenfield"})) {
         String[] signals = java.util.Arrays.copyOfRange(row, 1, row.length);
         assertFalse(row[0], route().includes(row[0]));
         assertTrue(row[0], route(signals).includes(row[0]));
         for (int i = 0; i < signals.length; i++) {
            var reduced = new java.util.ArrayList<>(List.of(signals)); reduced.remove(i);
            assertFalse(row[0] + " missing " + signals[i], route(reduced.toArray(String[]::new)).includes(row[0]));
         }
      }
   }
   @Test public void optionalProtocolsRequireEvidenceExtensionAndRealEndpoint() {
      for (String protocol : List.of("grpc", "kafka")) {
         assertFalse(route(protocol).includes(protocol));
         assertFalse(route(context(Set.of(protocol), Set.of(protocol), Set.of())).includes(protocol));
         assertFalse(route(context(Set.of(protocol), Set.of(), Set.of(protocol))).includes(protocol));
         assertTrue(route(context(Set.of(protocol), Set.of(protocol), Set.of(protocol))).at(protocol, "AUTHORING"));
      }
      assertTrue(route("websocket").at("websocket", "AUTHORING"));
      assertFalse(route("asyncapi", "greenfield").includes("scaffold-from-asyncapi"));
      assertTrue(route(context(Set.of("kafka", "asyncapi", "greenfield"), Set.of("kafka"), Set.of("kafka")))
         .at("scaffold-from-asyncapi", "INITIALIZING"));
   }
   @Test public void qaAndToolboxActivationIsStageAndWorkflowSpecific() {
      Plan basic = route();
      assertTrue(basic.at("test-flow", "CLARIFYING"));
      assertTrue(basic.at("requirement-clarification-test", "CLARIFYING"));
      assertTrue(basic.at("requirement-test-workbench", "DESIGNING"));
      assertTrue(basic.at("prd-to-xmind-testcases", "DESIGNING"));
      assertTrue(basic.at("test-case-quality-audit", "AUDITING"));
      assertFalse(basic.includes("ai-test-workflow-toolbox-skill"));
      for (String kind : List.of("regression", "log", "bug", "sql", "prompt", "linkage"))
         assertTrue(kind, route(kind).includes("ai-test-workflow-toolbox-skill"));
   }
}
