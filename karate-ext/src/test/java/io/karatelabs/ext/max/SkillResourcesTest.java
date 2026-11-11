package io.karatelabs.ext.max;

import io.karatelabs.ext.max.jsapi.Skill;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class SkillResourcesTest {
   @org.junit.Rule public org.junit.rules.TemporaryFolder temp = new org.junit.rules.TemporaryFolder();

   @Test
   public void rawCatalogContainsExactlyOriginal24PlusSixQaSkills() {
      Object json = io.karatelabs.common.Json.of(io.karatelabs.ext.common.help.ClasspathTextLoader.a(
         "META-INF/karate/skills/index.json")).value();
      List<?> entries = (List<?>) ((Map<?, ?>) json).get("skills");
      java.util.Set<Object> names = new java.util.HashSet<>();
      entries.forEach(entry -> assertTrue("duplicate catalog name", names.add(((Map<?, ?>) entry).get("name"))));
      assertEquals(30, names.size());
      assertTrue(names.containsAll(io.karatelabs.ext.testflow.stage.SkillRoutingFixtures.ORIGINAL));
      assertTrue(names.containsAll(io.karatelabs.ext.testflow.stage.SkillRoutingFixtures.QA));
   }

   @Test
   public void controlPlaneGuidanceDoesNotHideImplementedVerbs() throws Exception {
      String markdown = (String) new Skill().help("test-flow", null).get("markdown");
      assertFalse("implemented verbs incorrectly refused", markdown.contains("not available in this adapter"));
      assertFalse(markdown.contains("Later verbs are not available"));
      var root = temp.newFolder("profile").toPath();
      {
         var namespaces = new io.karatelabs.ext.max.run.MaxProfile(root, root.resolve("reports"), null)
            .namespaces(new io.karatelabs.js.Engine());
         String help = namespaces.stream().filter(n -> n.a().equals("TestFlow")).findFirst().orElseThrow().c();
         assertFalse("profile falsely refuses implemented verbs", help.contains("arrive in later plans"));
         for (String verb : List.of("review", "analyze", "export")) {
            assertTrue("skill omits " + verb, markdown.contains("TestFlow." + verb));
            assertTrue("profile omits " + verb, help.contains(verb + "("));
         }
      }
   }

   @Test
   @SuppressWarnings("unchecked")
   public void raw30CatalogDoesNotBypassOptionalExtensionFiltering() throws Exception {
      Map<?, ?> index = (Map<?, ?>) io.karatelabs.common.Json.of(io.karatelabs.ext.common.help.ClasspathTextLoader.a(
         "META-INF/karate/skills/index.json")).value();
      List<Map<String, Object>> raw = (List<Map<String, Object>>) index.get("skills");
      var filter = Skill.class.getDeclaredMethod("filterAvailable", List.class, java.util.Set.class);
      filter.setAccessible(true);
      List<Map<String, Object>> core = (List<Map<String, Object>>) filter.invoke(null, raw, java.util.Set.of());
      assertEquals(27, core.size());
      assertFalse(core.stream().anyMatch(s -> java.util.Set.of("grpc", "kafka", "scaffold-from-asyncapi").contains(s.get("name"))));
      List<Map<String, Object>> kafka = (List<Map<String, Object>>) filter.invoke(null, raw, java.util.Set.of("kafka"));
      assertEquals(29, kafka.size());
      assertTrue(kafka.stream().anyMatch(s -> "scaffold-from-asyncapi".equals(s.get("name"))));
      assertEquals(30, ((List<?>) filter.invoke(null, raw, java.util.Set.of("grpc", "kafka"))).size());
      assertTrue(new Skill().search("read-only test case quality audit").stream().anyMatch(s -> "test-case-quality-audit".equals(s.get("name"))));
      assertTrue(new Skill().flows().stream().anyMatch(s -> "test-flow".equals(s.get("name"))));
   }

   @Test
   public void catalogAndAllListedSkillResourcesAreAvailable() {
      Skill skill = new Skill();
      List<Map<String, Object>> catalog = skill.list();
      assertFalse("skill catalog must not be empty", catalog.isEmpty());
      assertTrue("rule-authoring must be listed", catalog.stream().anyMatch(item -> "rule-authoring".equals(item.get("name"))));
      for (Map<String, Object> item : catalog) {
         String name = (String) item.get("name");
         assertTrue(name, skill.help(name, null).get("markdown") instanceof String);
         Object topics = item.get("topics");
         if (topics instanceof List<?>) {
            for (Object topic : (List<?>) topics) {
               assertTrue(name + "/" + topic, skill.help(name, topic.toString()).get("markdown") instanceof String);
            }
         }
      }
   }
}
