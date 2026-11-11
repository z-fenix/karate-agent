package io.karatelabs.ext.testflow.stage;

import io.karatelabs.ext.common.help.ClasspathTextLoader;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.*;
import static io.karatelabs.ext.testflow.stage.SkillRoutingFixtures.*;

/** Offline CONTRACT scenarios. No model-quality, live behaviour or marginal-quality claim. */
public class PackagedSkillBehaviorIT {
   private String mode() {
      assumeTrue("explicit packaged contract opt-in", Boolean.getBoolean("TEST_FLOW_SKILL_EVAL"));
      assertEquals("packaged-routing", System.getProperty("test.flow.scenario"));
      String mode = System.getProperty("test.flow.skill.mode");
      assertTrue("baseline or application required", List.of("baseline", "application").contains(mode));
      System.out.println("CONTRACT packaged-routing mode=" + mode + "; live=NOT_RUN");
      return mode;
   }
   @Test public void directWebWithoutRecordingHasDedicatedAuthoringContract() {
      String mode = mode();
      assertNotNull("dedicated routing topic absent", ClasspathTextLoader.a("META-INF/karate/skills/test-flow/topics/routing.md"));
      if (mode.equals("baseline")) {
         // No-skill control has no packaged guidance, not a prediction of a live model's answer.
         assertEquals(List.of("missing-direct-web-guidance"), missing(Map.of(), "routing.md", "missing-direct-web-guidance"));
      } else {
         Plan plan = route(markdownPrototypeWithoutRecording());
         assertEquals("AUTHORING", plan.directWeb());
         assertFalse(plan.includes("record-to-check")); assertFalse(plan.includes("markup"));
         assertTrue(missing(resources("web-author", "web"), "web-authoring.md", "missing-direct-web-guidance").isEmpty());
      }
   }
   @Test public void protocolExclusionIsExplicitRatherThanAnUnavailableCapabilityClaim() {
      String mode = mode();
      if (mode.equals("application")) {
         Plan plan = route("grpc", "kafka");
         assertFalse(plan.includes("grpc")); assertFalse(plan.includes("kafka"));
         assertEquals("extension-or-service-unavailable", plan.exclusion("grpc"));
      } else {
         assertEquals(List.of("missing-protocol-policy"), missing(Map.of(), "routing.md", "missing-protocol-policy"));
      }
   }
   @Test public void designAndReadOnlyAuditHaveRequiredReferences() {
      String mode = mode();
      for (String path : List.of("requirement-test-workbench/topics/test-type-standards.md",
         "test-case-quality-audit/topics/audit-contract.md"))
         assertNotNull("missing normative design/audit contract " + path,
            ClasspathTextLoader.a("META-INF/karate/skills/" + path));
      if (mode.equals("application")) {
         assertTrue(missing(resources("design"), "test-type-standards.md", "design-contract").isEmpty());
         assertTrue(missing(resources("audit"), "audit-contract.md", "audit-contract").isEmpty());
      }
   }
   @Test public void toolboxLibrariesLoadAsReferenceWithoutFixtureFacts() {
      String mode = mode();
      assertNotNull("missing versioned rule library", ClasspathTextLoader.a("META-INF/karate/test-flow/toolbox/assets/SQL风险库.md"));
      if (mode.equals("application")) {
         Map<String, String> sql = resources("sql", "sql");
         assertTrue(missing(sql, "SQL风险库.md", "sql-library").isEmpty());
         assertFalse(sql.keySet().stream().anyMatch(p -> p.contains("table_data_volume") || p.contains("table_ddl") || p.contains("sample_") || p.contains("examples/")));
      } else {
         assertEquals(List.of("sql-library"), missing(Map.of(), "SQL风险库.md", "sql-library"));
      }
   }
   private List<String> missing(Map<String, String> resources, String suffix, String violation) {
      return resources.keySet().stream().anyMatch(p -> p.endsWith(suffix)) ? List.of() : List.of(violation);
   }
}
