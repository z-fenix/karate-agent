package io.karatelabs.ext.testflow.stage;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.help.ClasspathTextLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;
import static io.karatelabs.ext.testflow.stage.SkillRoutingFixtures.*;

public class SkillResourceRepositoryTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();
   @Test public void everyManifestAssetResolvesWithVersionAndDigest() {
      Object repository = create("SkillResourceRepository");
      assertEquals(List.of(), call(repository, "validateManifest"));
      Map<?, ?> manifest = (Map<?, ?>) Json.of(required("META-INF/karate/test-flow/resource-manifest.json")).value();
      List<?> assets = (List<?>) manifest.get("assets");
      assertTrue("normative assets must not be reduced to six main files", assets.size() > 80);
      for (Object raw : assets) {
         Map<?, ?> asset = (Map<?, ?>) raw;
         String path = (String) asset.get("path");
         assertNotNull(path, ClasspathTextLoader.a(path));
         assertFalse(path, ((String) asset.get("sourceVersion")).isBlank());
         assertTrue(path, ((String) asset.get("sha256")).matches("[0-9a-f]{64}"));
         assertTrue(path, ((String) asset.get("sourceSha256")).matches("[0-9a-f]{64}"));
         assertFalse(path, path.contains("examples/") || path.endsWith(".sh") || path.contains(".DS_Store"));
      }
   }
   @Test public void loadsSixMainSkillsTopicsPrdSchemasAndViewers() {
      Object repository = create("SkillResourceRepository");
      for (String name : QA) assertFalse(name, ((String) call(repository, "loadSkill", name)).isBlank());
      for (String[] row : List.of(
         new String[]{"test-flow", "topics/routing.md"},
         new String[]{"test-flow", "topics/execution-and-reports.md"},
         new String[]{"requirement-test-workbench", "topics/output-contract.md"},
         new String[]{"requirement-test-workbench", "topics/test-suite-grouping.md"},
         new String[]{"requirement-test-workbench", "topics/test-type-standards.md"},
         new String[]{"requirement-test-workbench", "topics/pencil-snapshot.md"},
         new String[]{"test-case-quality-audit", "topics/audit-contract.md"},
         new String[]{"prd-to-xmind-testcases", "references/testcase-structure.md"}))
         assertFalse(String.join("/", row), ((String) call(repository, "loadReference", row[0], row[1])).isBlank());
      for (String file : List.of("clarification-report.schema.json", "canonical-case.schema.json",
         "analysis-envelope.schema.json", "analysis-report.schema.json", "viewer/design-report.html", "viewer/mindmap-viewer.html"))
         required("META-INF/karate/test-flow/" + file);
   }
   @Test public void refusesTraversalUnknownSkillsAndNonManifestReferences() {
      Object repository = create("SkillResourceRepository");
      for (String name : List.of("../api", "API", "api/../api", "web-browser", "api!"))
         assertThrows(name, IllegalArgumentException.class, () -> call(repository, "loadSkill", name));
      for (String relative : List.of("../api/skill.md", "/etc/passwd", "topics/../../index.json",
         "topics\\routing.md", "topics/%2e%2e/routing.md", "file:/tmp/a", "topics/missing.md"))
         assertThrows(relative, IllegalArgumentException.class,
            () -> call(repository, "loadReference", "test-flow", relative));
   }
   @Test public void unpackedResourcesRejectSymlinksAndReportBrokenManifestEntries() throws Exception {
      Path root = temp.newFolder("resources").toPath();
      Path skills = root.resolve("META-INF/karate/skills"); Files.createDirectories(skills.resolve("test-flow"));
      Files.writeString(skills.resolve("index.json"), "{\"skills\":[{\"name\":\"test-flow\",\"topics\":[]}]}");
      Path external = temp.newFile("outside.md").toPath(); Files.writeString(external, "not a resource");
      Files.createSymbolicLink(skills.resolve("test-flow/skill.md"), external);
      Object repository = type("SkillResourceRepository").getConstructor(Path.class).newInstance(root);
      assertThrows(SecurityException.class, () -> call(repository, "loadSkill", "test-flow"));
      Files.createDirectories(root.resolve("META-INF/karate/test-flow"));
      Files.writeString(root.resolve("META-INF/karate/test-flow/resource-manifest.json"),
         "{\"version\":\"1\",\"assets\":[{\"path\":\"META-INF/karate/test-flow/missing.md\",\"sourceVersion\":\"1\",\"source\":\"source.md\",\"sourceSha256\":\"" + "0".repeat(64) + "\",\"sha256\":\"" + "0".repeat(64) + "\",\"classification\":\"normative\"}]}");
      assertFalse(((List<?>) call(repository, "validateManifest")).isEmpty());
   }
   @Test public void packagedYamlContractsAndInputTemplatesRemainParseableMappings() {
      Object repository = create("SkillResourceRepository");
      for (String relative : List.of("references/sql-analysis/sql_input_contract.yaml",
         "templates/bug_input.yaml", "templates/log_input.yaml", "templates/sql_input.yaml")) {
         String text = (String) call(repository, "loadReference", "ai-test-workflow-toolbox-skill", relative);
         Object yaml;
         try { yaml = new org.yaml.snakeyaml.Yaml(new org.yaml.snakeyaml.constructor.SafeConstructor(
            new org.yaml.snakeyaml.LoaderOptions())).load(text); }
         catch (RuntimeException e) { throw new AssertionError("invalid packaged YAML " + relative, e); }
         assertTrue(relative, yaml instanceof Map<?, ?>);
      }
   }
   @Test public void routedLegacyRecordingSkillPreservesItsSharedSafetyRules() {
      String routed = (String) call(create("SkillResourceRepository"), "loadSkill", "record-to-api");
      assertEquals(new io.karatelabs.ext.max.jsapi.Skill().help("record-to-api", null).get("markdown"), routed);
      assertFalse("shared safety rules must be expanded for stage consumers", routed.contains("{{rules}}"));
   }
   @Test public void approvedToolboxWorkflowsOutputsSystemLibrariesAndAuxiliaryAssetsAreComplete() {
      Object repository = create("SkillResourceRepository");
      for (String relative : List.of(
         "workflows/回归测试工作流.md", "workflows/regression_testing.md", "workflows/日志排查工作流.md",
         "workflows/Bug分析工作流.md", "workflows/SQL分析工作流.md", "workflows/Prompt测试工作流.md", "workflows/联动工作流.md",
         "outputs/回归测试清单输出格式.md", "outputs/日志排查输出格式.md", "outputs/Bug分析输出格式.md", "outputs/SQL分析输出格式.md", "outputs/Prompt测试报告输出格式.md",
         "system/AI测试工作台总规则.md", "system/风险等级规则.md", "system/人工复核规则.md",
         "assets/历史Bug库.md", "assets/日志规律库.md", "assets/SQL风险库.md", "assets/回归规则库.md", "assets/Prompt测试案例库.md",
         "prompts/SQL分析助手Prompt.md", "prompts/Bug分析助手Prompt.md", "prompts/日志排查助手Prompt.md", "prompts/回归测试助手Prompt.md", "prompts/Prompt测试助手Prompt.md",
         "templates/bug_input.yaml", "templates/log_input.yaml", "templates/sql_input.yaml", "templates/release_change.md", "templates/prompt_test_plan.md", "records/运行记录模板.md",
         "references/sql-analysis/sql_input_contract.yaml", "references/regression-test/输入契约-回归.md"))
         assertFalse(relative, ((String) call(repository, "loadReference", "ai-test-workflow-toolbox-skill", relative)).isBlank());
   }
   @Test public void toolboxReferencesAreLoadedByTheDedicatedRepository() {
      Object repository = create("SkillResourceRepository");
      assertFalse(((String) call(repository, "loadReference", "ai-test-workflow-toolbox-skill",
         "workflows/SQL分析工作流.md")).isBlank());
      assertFalse(((String) call(repository, "loadReference", "ai-test-workflow-toolbox-skill",
         "references/prompt-test/稳定性检查清单.md")).isBlank());
   }
   @Test public void manifestDeclaresEveryNormativeMarkdownFileLinkAndNoBrokenLinks() {
      Map<?, ?> manifest = (Map<?, ?>) Json.of(required("META-INF/karate/test-flow/resource-manifest.json")).value();
      for (Object raw : (List<?>) manifest.get("assets")) {
         Map<?, ?> asset = (Map<?, ?>) raw; String path = (String) asset.get("path");
         if (!path.endsWith(".md") || !(path.contains("/test-flow/toolbox/") ||
            QA.stream().anyMatch(q -> path.contains("/skills/" + q + "/")))) continue;
         var matcher = java.util.regex.Pattern.compile("\\]\\(([^)]+)\\)").matcher(required(path));
         while (matcher.find()) {
            String link = matcher.group(1);
            if (link.contains(":" ) || link.startsWith("#")) continue;
            String target = Path.of(path).getParent().resolve(link.split("#")[0]).normalize().toString();
            // Directory discovery links are allowed, but file links must resolve and be manifested.
            if (!target.matches(".*\\.[a-zA-Z0-9]+$")) {
               assertNotNull(path + " -> " + target, ClasspathTextLoader.class.getClassLoader().getResource(target));
               continue;
            }
            assertNotNull(path + " -> " + target, ClasspathTextLoader.a(target));
            assertTrue("unmanifested reference " + target, ((List<?>) asset.get("references")).contains(target));
         }
      }
   }
   @Test public void designAuditAndToolboxResourcesAreSelectedNotGloballyDumped() {
      Map<String, String> design = resources("design");
      assertTrue(design.keySet().toString(), design.keySet().stream().anyMatch(p -> p.endsWith("test-type-standards.md")));
      assertTrue(design.keySet().stream().anyMatch(p -> p.endsWith("general-testcases-standard.md")));
      assertFalse(design.keySet().stream().anyMatch(p -> p.contains("toolbox/")));
      Map<String, String> audit = resources("audit");
      assertTrue(audit.keySet().stream().anyMatch(p -> p.endsWith("audit-contract.md")));
      assertTrue(audit.keySet().stream().anyMatch(p -> p.contains("review/")));
      Map<String, String> sql = resources("sql", "sql");
      assertTrue(sql.keySet().stream().anyMatch(p -> p.endsWith("assets/SQL风险库.md")));
      assertTrue(sql.keySet().stream().anyMatch(p -> p.endsWith("workflows/SQL分析工作流.md")));
      assertFalse(sql.keySet().stream().anyMatch(p -> p.contains("table_ddl") || p.contains("table_data_volume") || p.contains("history-bugs") || p.contains("sample_")));
      assertFalse("Prompt-specific joint-test system is not SQL guidance", sql.keySet().stream().anyMatch(p -> p.endsWith("test_assistant_system.md")));
      assertFalse(sql.keySet().stream().anyMatch(p -> p.endsWith("workflows/Bug分析工作流.md")));
   }
   @Test public void workflowDependencyClosureIsDeterministicAndExcludesInputFixturesForEveryKind() {
      SkillResourceRepository repository = new SkillResourceRepository();
      for (String[] row : List.of(
         new String[]{"bug", "assets/日志规律库.md", "references/log-analysis/log_pattern_history.md"},
         new String[]{"log", "references/log-analysis/exception_type_map.md", "outputs/missing_evidence_checklist.md"},
         new String[]{"sql", "references/sql-analysis/sql_input_contract.yaml", "outputs/SQL分析输出格式.md"},
         new String[]{"prompt", "templates/team_output_columns.md", "records/运行记录模板.md"},
         new String[]{"regression-scope", "references/regression-test/history-bugs-order.md", "workflows/regression_testing.md"},
         new String[]{"linkage", "workflows/Bug分析工作流.md", "workflows/SQL分析工作流.md"})) {
         Map<String, String> first = repository.resourcesForStage(row[0], SkillRoutingContext.empty());
         assertEquals(List.copyOf(first.keySet()), List.copyOf(repository.resourcesForStage(row[0], SkillRoutingContext.empty()).keySet()));
         for (int i = 1; i < row.length; i++) assertTrue(row[0] + " missing " + row[i],
            first.containsKey("META-INF/karate/test-flow/toolbox/" + row[i]));
         assertFalse(first.keySet().toString(), first.keySet().stream().anyMatch(p ->
            p.endsWith("templates/sql_input.yaml") || p.endsWith("templates/bug_input.yaml") ||
            p.endsWith("templates/log_input.yaml") || p.endsWith("templates/release_change.md") ||
            p.endsWith("templates/prompt_test_plan.md") || p.contains("table_ddl") ||
            p.contains("table_data_volume") || p.contains("api_sql_mapping") || p.contains("待测Prompt-") ||
            p.contains("_template_regression")));
      }
   }

   @Test public void dependencyCyclesTerminateButUnlistedFixtureTraversalAndDigestChangesFailClosed() throws Exception {
      Path root = temp.newFolder("closure").toPath();
      String manifestPath = "META-INF/karate/test-flow/resource-manifest.json";
      Map<String, Object> document = Json.of(required(manifestPath)).value();
      @SuppressWarnings("unchecked") List<Map<String, Object>> entries = (List<Map<String, Object>>) document.get("assets");
      for (Map<String, Object> asset : entries) {
         Path target = root.resolve((String) asset.get("path"));
         Files.createDirectories(target.getParent());
         Files.writeString(target, required((String) asset.get("path")));
      }
      Path catalog = root.resolve("META-INF/karate/skills/index.json");
      Files.writeString(catalog, required("META-INF/karate/skills/index.json"));
      String prefix = "META-INF/karate/test-flow/toolbox/";
      Map<String, Object> library = entries.stream().filter(a -> (prefix + "assets/日志规律库.md").equals(a.get("path"))).findFirst().orElseThrow();
      library.put("requiredReferences", List.of(prefix + "workflows/Bug分析工作流.md"));
      Files.writeString(root.resolve(manifestPath), Json.of(document).toString());
      SkillResourceRepository repository = new SkillResourceRepository(root);
      assertTrue(repository.resourcesForStage("bug", SkillRoutingContext.empty()).containsKey(prefix + "assets/日志规律库.md"));
      for (String invalid : List.of(prefix + "missing.md", prefix + "templates/sql_input.yaml", prefix + "../escape.md")) {
         library.put("requiredReferences", List.of(invalid));
         Files.writeString(root.resolve(manifestPath), Json.of(document).toString());
         assertThrows(invalid, IllegalArgumentException.class, () -> repository.resourcesForStage("bug", SkillRoutingContext.empty()));
         assertFalse(repository.validateManifest().isEmpty());
      }
      library.put("requiredReferences", List.of());
      Files.writeString(root.resolve(manifestPath), Json.of(document).toString());
      Files.writeString(root.resolve(prefix + "assets/日志规律库.md"), "tampered dependency");
      assertThrows(IllegalArgumentException.class, () -> repository.resourcesForStage("bug", SkillRoutingContext.empty()));
   }

   static String required(String path) { String text = ClasspathTextLoader.a(path); assertNotNull("missing " + path, text); return text; }
}
