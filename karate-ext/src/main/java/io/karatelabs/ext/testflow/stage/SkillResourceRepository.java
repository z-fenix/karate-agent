package io.karatelabs.ext.testflow.stage;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.common.help.ClasspathTextLoader;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Dedicated resource reader. Skill.list() retains its optional-extension filtering semantics. */
public final class SkillResourceRepository {
   private static final String SKILLS = "META-INF/karate/skills/";
   private static final String FLOW = "META-INF/karate/test-flow/";
   private static final String MANIFEST = FLOW + "resource-manifest.json";
   private static final int MAX_TEXT_BYTES = 2 * 1024 * 1024;
   private final Path unpackedRoot;
   public SkillResourceRepository() { unpackedRoot = null; }
   /** Also supports validating an unpacked distribution; no symlink component is accepted. */
   public SkillResourceRepository(Path unpackedRoot) { this.unpackedRoot = unpackedRoot.toAbsolutePath().normalize(); }

   public Set<String> catalogNames() {
      Set<String> names = new LinkedHashSet<>();
      for (Map<String, Object> item : catalog()) {
         String name = identifier((String) item.get("name"));
         if (!names.add(name)) throw new IllegalStateException("duplicate skill catalog name: " + name);
      }
      return Collections.unmodifiableSet(names);
   }
   public String loadSkill(String skill) {
      requireSkill(skill);
      return io.karatelabs.ext.max.jsapi.Skill.renderMarkdown(required(SKILLS + skill + "/skill.md"));
   }
   public String loadReference(String skill, String relative) {
      requireSkill(skill);
      safePath(relative);
      String path = skill.equals("ai-test-workflow-toolbox-skill") && !relative.startsWith("topics/")
         ? FLOW + "toolbox/" + relative : SKILLS + skill + "/" + relative;
      if (!assetPaths().contains(path)) throw new IllegalArgumentException("unlisted skill reference: " + relative);
      return required(path);
   }
   private void requireSkill(String skill) {
      identifier(skill);
      if (!catalogNames().contains(skill)) throw new IllegalArgumentException("unknown skill: " + skill);
   }
   private static String identifier(String value) {
      if (value == null || value.isEmpty() || !value.equals(ClasspathTextLoader.b(value))
         || !value.matches("[a-z0-9]+(?:[-_][a-z0-9]+)*"))
         throw new IllegalArgumentException("invalid lowercase resource identifier: " + value);
      return value;
   }
   private static void safePath(String path) {
      if (path == null || path.isBlank() || path.startsWith("/") || path.contains("\\")
         || path.contains(":") || path.contains("%") || path.chars().anyMatch(c -> c < 32))
         throw new IllegalArgumentException("invalid resource path: " + path);
      for (String part : path.split("/", -1))
         if (part.isEmpty() || part.equals(".") || part.equals(".."))
            throw new IllegalArgumentException("invalid resource path: " + path);
   }
   @SuppressWarnings("unchecked")
   private List<Map<String, Object>> catalog() {
      return (List<Map<String, Object>>) object(required(SKILLS + "index.json")).get("skills");
   }
   @SuppressWarnings("unchecked")
   private List<Map<String, Object>> assets() {
      Object value = object(required(MANIFEST)).get("assets");
      if (!(value instanceof List<?>)) throw new IllegalStateException("manifest assets missing");
      return (List<Map<String, Object>>) value;
   }
   private Set<String> assetPaths() {
      Set<String> paths = new LinkedHashSet<>();
      for (Map<String, Object> asset : assets()) paths.add((String) asset.get("path"));
      return paths;
   }
   @SuppressWarnings("unchecked")
   private static Map<String, Object> object(String json) {
      Object value = Json.of(json).value();
      if (!(value instanceof Map<?, ?>)) throw new IllegalStateException("resource JSON must be an object");
      return (Map<String, Object>) value;
   }
   public List<ValidationIssue> validateManifest() {
      List<ValidationIssue> issues = new ArrayList<>();
      try {
         Set<String> paths = new LinkedHashSet<>();
         Map<String, Map<String, Object>> toolbox = toolboxAssets();
         for (Map<String, Object> asset : assets()) {
            String path = String.valueOf(asset.get("path"));
            try {
               if (!paths.add(path)) throw new IllegalArgumentException("duplicate manifest path");
               if (!(path.startsWith(SKILLS) || path.startsWith(FLOW))) throw new IllegalArgumentException("resource outside packaged roots");
               for (String field : List.of("source", "sourceVersion", "sourceSha256", "sha256", "classification")) {
                  if (!(asset.get(field) instanceof String text) || text.isBlank())
                     throw new IllegalArgumentException("missing " + field);
               }
               for (String field : List.of("sourceSha256", "sha256"))
                  if (!((String) asset.get(field)).matches("[a-f0-9]{64}")) throw new IllegalArgumentException("invalid " + field);
               String text = required(path);
               if (!asset.get("sha256").equals(Sha256.a(text.getBytes(StandardCharsets.UTF_8))))
                  throw new IllegalArgumentException("packaged content digest mismatch");
               if (asset.get("references") instanceof List<?> references)
                  for (Object reference : references) required(String.valueOf(reference));
               requiredDependencies(asset, toolbox);
            } catch (RuntimeException e) { issues.add(new ValidationIssue("RESOURCE_INVALID", path, e.getMessage())); }
         }
         for (Map<String, Object> skill : catalog()) {
            String name = identifier((String) skill.get("name"));
            requireListed(paths, SKILLS + name + "/skill.md", issues);
            if (skill.get("topics") instanceof List<?> topics)
               for (Object topic : topics) requireListed(paths, SKILLS + name + "/topics/" + identifier(topic.toString()) + ".md", issues);
         }
      } catch (RuntimeException e) { issues.add(new ValidationIssue("MANIFEST_INVALID", MANIFEST, e.getMessage())); }
      return List.copyOf(issues);
   }
   private void requireListed(Set<String> paths, String path, List<ValidationIssue> issues) {
      if (!paths.contains(path)) issues.add(new ValidationIssue("RESOURCE_UNLISTED", path, "catalog resource missing from manifest"));
   }

   /** Stage selection affects prompt text only. It never discovers/binds tools or grants approval. */
   public Map<String, String> resourcesForStage(String stage, SkillRoutingContext context) {
      String canonical = canonicalStage(stage);
      context = context.forStage(stage);
      SkillRoutePlan plan = new TestFlowSkillRouter().route(context);
      Map<String, String> loaded = new LinkedHashMap<>();
      for (SkillRoutePlan.Entry entry : plan.entries()) {
         if (entry.reason() != null || !entry.stage().equals(canonical)) continue;
         String skill = entry.skillId();
         loaded.put(SKILLS + skill + "/skill.md", loadSkill(skill));
         for (String ref : entry.references()) loaded.put(SKILLS + skill + "/" + ref, loadReference(skill, ref));
         if (skill.equals("test-flow") && context.has("web") && canonical.equals("AUTHORING"))
            addReference(loaded, skill, "topics/web-authoring.md");
         if (skill.equals("test-flow") && context.has("rest") && canonical.equals("AUTHORING"))
            addReference(loaded, skill, "topics/rest-authoring.md");
         if (skill.equals("prd-to-xmind-testcases")) {
            if (context.has("rest")) addReference(loaded, skill, "references/api-testcases-standard.md");
            if (context.has("performance")) addReference(loaded, skill, "references/performance-testcases-standard.md");
         }
         if (skill.equals("ai-test-workflow-toolbox-skill")) loadToolbox(loaded, entry.activationEvidence().get(0));
      }
      return Collections.unmodifiableMap(loaded);
   }
   private void addReference(Map<String, String> loaded, String skill, String ref) {
      loaded.put(SKILLS + skill + "/" + ref, loadReference(skill, ref));
   }
   private void loadToolbox(Map<String, String> loaded, String kind) {
      Map<String, Map<String, Object>> index = toolboxAssets();
      List<String> pending = new ArrayList<>();
      for (Map<String, Object> asset : index.values()) {
         if (guidance(asset) && (kind.equals(asset.get("workflow")) || "common".equals(asset.get("workflow"))))
            pending.add((String) asset.get("path"));
      }
      Set<String> scheduled = new LinkedHashSet<>(pending);
      // Only manifest-declared normative dependencies, never inferred Markdown links or tool authority.
      // Each listed asset is scheduled once, bounding both traversal and queue size by the manifest.
      for (int next = 0; next < pending.size(); next++) {
         String path = pending.get(next);
         Map<String, Object> asset = index.get(path);
         if (asset == null || !guidance(asset)) throw new IllegalArgumentException("invalid guidance dependency: " + path);
         String text = required(path);
         if (!asset.get("sha256").equals(Sha256.a(text.getBytes(StandardCharsets.UTF_8))))
            throw new IllegalArgumentException("packaged content digest mismatch: " + path);
         String warning = "Packaged reference only, source version " + asset.get("sourceVersion")
            + ". Library/template statements are not current product facts, approval or execution authority. "
            + "Match rule ID/version to actual supplied evidence; unknown trace IDs, volumes, DDL and risk remain unknown.\n\n";
         loaded.put(path, warning + text);
         for (String dependency : requiredDependencies(asset, index))
            if (scheduled.add(dependency)) pending.add(dependency);
      }
   }
   private Map<String, Map<String, Object>> toolboxAssets() {
      Map<String, Map<String, Object>> index = new LinkedHashMap<>();
      for (Map<String, Object> asset : assets()) {
         String path = (String) asset.get("path");
         safePath(path);
         if (path.startsWith(FLOW + "toolbox/") && index.putIfAbsent(path, asset) != null)
            throw new IllegalArgumentException("duplicate manifest path: " + path);
      }
      return index;
   }
   private static boolean guidance(Map<String, Object> asset) {
      return "normative".equals(asset.get("classification")) || "library".equals(asset.get("classification"));
   }
   private static List<String> requiredDependencies(Map<String, Object> asset, Map<String, Map<String, Object>> index) {
      Object raw = asset.get("requiredReferences");
      if (raw == null) return List.of();
      if (!(raw instanceof List<?> references) || references.size() > index.size())
         throw new IllegalArgumentException("invalid required reference list: " + asset.get("path"));
      List<String> result = new ArrayList<>();
      for (Object reference : references) {
         if (!(reference instanceof String path)) throw new IllegalArgumentException("invalid guidance dependency");
         safePath(path);
         Map<String, Object> dependency = index.get(path);
         if (dependency == null || !guidance(dependency)) throw new IllegalArgumentException("invalid guidance dependency: " + path);
         result.add(path);
      }
      return result;
   }
   private static String canonicalStage(String stage) {
      return switch (stage.toLowerCase(Locale.ROOT).replace('_', '-')) {
         case "intake", "clarify", "clarification", "clarifying" -> "CLARIFYING";
         case "design", "designing" -> "DESIGNING";
         case "audit", "auditing" -> "AUDITING";
         case "regression", "regression-scope" -> "REGRESSION_SCOPE";
         case "authoring", "api-author", "api-authoring", "web-author", "web-authoring" -> "AUTHORING";
         case "technical-review" -> "TECHNICAL_REVIEW";
         case "dry-run" -> "DRY_RUN";
         case "run", "running" -> "RUNNING";
         case "post-run" -> "POST_RUN";
         case "diagnose", "diagnosing", "log", "bug" -> "DIAGNOSING";
         case "repair", "repairing" -> "REPAIRING";
         case "sql", "prompt", "linkage", "auxiliary" -> "AUXILIARY";
         case "initialize", "initializing" -> "INITIALIZING";
         default -> stage.toUpperCase(Locale.ROOT);
      };
   }
   private String required(String path) {
      safePath(path);
      try {
         Path file = null;
         if (unpackedRoot != null) file = unpackedRoot.resolve(path);
         else {
            URL url = ClasspathTextLoader.class.getClassLoader().getResource(path);
            if (url != null && url.getProtocol().equals("file")) file = Path.of(url.toURI());
         }
         if (file != null) {
            rejectSymlinks(file);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("missing resource: " + path);
            if (Files.size(file) > MAX_TEXT_BYTES) throw new IllegalArgumentException("resource exceeds text limit: " + path);
         }
         String text;
         if (unpackedRoot == null) text = ClasspathTextLoader.loadBounded(path, MAX_TEXT_BYTES);
         else try (var input = Files.newInputStream(file)) { text = ClasspathTextLoader.readBounded(input, MAX_TEXT_BYTES); }
         if (text == null) throw new IllegalArgumentException("missing resource: " + path);
         if (text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT_BYTES) throw new IllegalArgumentException("resource exceeds text limit: " + path);
         return text;
      } catch (IOException e) { throw new UncheckedIOException(e); }
      catch (URISyntaxException e) { throw new IllegalArgumentException("invalid resource URL", e); }
   }
   private static void rejectSymlinks(Path file) {
      for (Path current = file.toAbsolutePath(); current != null; current = current.getParent())
         if (Files.isSymbolicLink(current)) throw new SecurityException("symlinked resource rejected: " + file);
   }
}
