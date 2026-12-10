package io.karatelabs.ext.testflow.release;

import io.karatelabs.common.Json;
import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.ServiceLoader;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import static org.junit.Assert.*;

/** Small, test-only inspector of the actual packaged bytes. Never invokes Maven or extracts a JAR. */
final class DistributionJar implements AutoCloseable {
   static final String SERVICE = "META-INF/services/io.karatelabs.cli.CliCommandProvider";
   private static final String PROVIDER = "io.karatelabs.ext.max.MaxCliCommandProvider";
   private static final String SKILLS = "META-INF/karate/skills/";
   private static final String FLOW = "META-INF/karate/test-flow/";
   private static final int MAX_RESOURCE = 2 * 1024 * 1024;
   private static final Set<String> EXPECTED_SKILLS = Set.of(
      "getting-started", "cli", "launch", "api", "assertions", "grpc", "kafka", "websocket",
      "mock", "migration", "coverage", "rule-authoring", "rating-setup", "twin-authoring",
      "app-authoring", "requirements", "link", "review", "record-to-check", "record-to-api",
      "markup", "api-governance", "scaffold-from-openapi", "scaffold-from-asyncapi",
      "test-flow", "requirement-clarification-test", "requirement-test-workbench",
      "test-case-quality-audit", "prd-to-xmind-testcases", "ai-test-workflow-toolbox-skill");
   private final Path path;
   private final JarFile jar;

   DistributionJar(Path path) throws IOException {
      this.path = path.toAbsolutePath().normalize();
      jar = new JarFile(this.path.toFile());
   }
   Path path() { return path; }

   static DistributionJar locateBuiltAgent() throws Exception {
      Path root = Path.of(DistributionJar.class.getProtectionDomain().getCodeSource()
         .getLocation().toURI()).getParent().getParent().getParent();
      assertTrue("cannot locate reactor root: " + root, Files.isRegularFile(root.resolve("pom.xml")));
      String version = xmlRoot(root.resolve("pom.xml")).getElementsByTagName("version").item(0).getTextContent().trim();
      assertTrue("invalid reactor version", version.matches("[A-Za-z0-9_.-]+"));
      Path built = root.resolve("karate-agent/target/karate-agent-" + version + ".jar");
      assertTrue("actual shaded agent missing: " + built
         + "; run mvn -o -pl karate-agent -am -DskipTests package first (no source fallback)",
         Files.isRegularFile(built));
      long builtTime = Files.getLastModifiedTime(built).toMillis();
      List<Path> inputs = new ArrayList<>(List.of(root.resolve("pom.xml")));
      for (String module : List.of("karate-core", "karate-ext", "karate-agent")) {
         inputs.add(root.resolve(module + "/pom.xml"));
         Path main = root.resolve(module + "/src/main");
         if (Files.isDirectory(main)) try (var files = Files.walk(main)) {
            inputs.addAll(files.filter(Files::isRegularFile).toList());
         }
      }
      for (Path input : inputs) assertTrue("stale shaded artifact; rebuild after " + input,
         Files.getLastModifiedTime(input).toMillis() <= builtTime);
      DistributionJar result = new DistributionJar(built);
      try {
         result.verifyShadedIdentity();
         System.out.println("Actual shaded agent: " + built + "; bytes=" + Files.size(built)
            + "; sha256=" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(built))));
         return result;
      } catch (Throwable failure) { result.close(); throw failure; }
   }

   static org.w3c.dom.Element xmlRoot(Path file) throws Exception {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
      factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
      return factory.newDocumentBuilder().parse(file.toFile()).getDocumentElement();
   }

   void verifyShadedIdentity() throws Exception {
      assertNotNull("not a runnable shaded agent: manifest missing", jar.getManifest());
      assertEquals("not the shaded agent entry point", "io.karatelabs.Main",
         jar.getManifest().getMainAttributes().getValue("Main-Class"));
      for (String entry : List.of("io/karatelabs/Main.class", "io/karatelabs/ext/max/TestFlowCommand.class",
            "picocli/CommandLine.class", SERVICE, FLOW + "resource-manifest.json"))
         assertNotNull("not a shaded agent: missing " + entry, jar.getJarEntry(entry));
   }

   byte[] bytes(String name) throws IOException {
      assertTrue("unsupported resource path: " + name, safe(name));
      JarEntry entry = jar.getJarEntry(name);
      assertNotNull("missing packaged resource: " + name, entry);
      assertTrue("oversized packaged resource: " + name, entry.getSize() >= 0 && entry.getSize() <= MAX_RESOURCE);
      try (var input = jar.getInputStream(entry)) {
         byte[] result = input.readNBytes(MAX_RESOURCE + 1);
         assertTrue("oversized packaged resource: " + name, result.length <= MAX_RESOURCE);
         assertEquals("truncated packaged resource: " + name, entry.getSize(), result.length);
         return result;
      }
   }
   private static boolean safe(String name) {
      return name != null && !name.startsWith("/") && !name.contains("\\") && !name.contains(":")
         && !name.contains("%") && name.chars().noneMatch(c -> c < 32)
         && java.util.Arrays.stream(name.split("/", -1)).noneMatch(s -> s.isEmpty() || s.equals(".") || s.equals(".."));
   }
   @SuppressWarnings("unchecked")
   private Map<String, Object> json(String name) throws IOException {
      return (Map<String, Object>) Json.parseStrict(new String(bytes(name), StandardCharsets.UTF_8));
   }
   @SuppressWarnings("unchecked")
   Resources verifyResources() throws Exception {
      Map<String, Object> manifest = json(FLOW + "resource-manifest.json");
      assertEquals("karate-test-flow-resource-manifest/v1", manifest.get("schema"));
      List<Map<String, Object>> assets = (List<Map<String, Object>>) manifest.get("assets");
      Set<String> listed = new LinkedHashSet<>();
      for (Map<String, Object> asset : assets) {
         String name = (String) asset.get("path");
         assertTrue("resource outside packaged roots: " + name, name.startsWith(SKILLS) || name.startsWith(FLOW));
         assertTrue("duplicate manifest resource: " + name, listed.add(name));
         assertEquals("packaged digest mismatch: " + name, asset.get("sha256"),
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes(name))));
      }
      for (Map<String, Object> asset : assets) {
         for (String field : List.of("references", "requiredReferences")) {
            if (asset.get(field) instanceof List<?> refs) for (Object ref : refs) {
               assertTrue("unlisted dependency: " + ref, listed.contains(ref));
               bytes((String) ref);
            }
         }
      }
      Set<String> names = new LinkedHashSet<>();
      for (Map<String, Object> skill : (List<Map<String, Object>>) json(SKILLS + "index.json").get("skills")) {
         String name = (String) skill.get("name");
         assertTrue("duplicate skill: " + name, names.add(name));
         List<String> paths = new ArrayList<>(List.of(SKILLS + name + "/skill.md"));
         if (skill.get("topics") instanceof List<?> topics) for (Object topic : topics)
            paths.add(SKILLS + name + "/topics/" + topic + ".md");
         for (String resource : paths) {
            assertTrue("unlisted catalog resource: " + resource, listed.contains(resource));
            bytes(resource);
         }
      }
      assertEquals("raw catalog must retain original 24 plus six", EXPECTED_SKILLS, names);
      for (String required : List.of("analysis-envelope.schema.json", "analysis-report.schema.json",
            "bug-draft.schema.json", "canonical-case.schema.json", "clarification-report.schema.json",
            "source-manifest.schema.json", "viewer/design-report.html", "viewer/mindmap-viewer.html"))
         assertTrue("missing required asset: " + required, listed.contains(FLOW + required));
      long toolbox = listed.stream().filter(p -> p.startsWith(FLOW + "toolbox/")).count();
      assertTrue("missing toolbox closure", toolbox >= 68);
      // Also exercise the packaged production repository, isolated from every Maven dependency.
      try (URLClassLoader loader = loader()) {
         Object repository = loader.loadClass("io.karatelabs.ext.testflow.stage.SkillResourceRepository").getConstructor().newInstance();
         Object issues = repository.getClass().getMethod("validateManifest").invoke(repository);
         assertEquals("packaged repository validation: " + issues, List.of(), issues);
      }
      return new Resources(names.size(), assets.size(), toolbox);
   }
   record Resources(int skills, int assets, long toolboxAssets) {}

   List<String> serviceProviders() throws IOException {
      if (jar.getJarEntry(SERVICE) == null) return List.of();
      return new String(bytes(SERVICE), StandardCharsets.UTF_8).lines()
         .map(s -> s.split("#", 2)[0].trim()).filter(s -> !s.isEmpty()).toList();
   }
   private URLClassLoader loader() throws IOException {
      return new URLClassLoader(new java.net.URL[]{path.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
   }
   @SuppressWarnings({"rawtypes", "unchecked"})
   void verifyLoadedProvider() throws Exception {
      try (URLClassLoader loader = loader()) {
         Class api = loader.loadClass("io.karatelabs.cli.CliCommandProvider");
         Object provider = null;
         for (Object candidate : ServiceLoader.load(api, loader))
            if (candidate.getClass().getName().equals(PROVIDER)) provider = candidate;
         assertNotNull("packaged ServiceLoader provider missing: " + PROVIDER, provider);
         assertEquals(path.toUri().toURL(), provider.getClass().getProtectionDomain().getCodeSource().getLocation());
         List<?> commands = (List<?>) api.getMethod("commands").invoke(provider);
         assertTrue("packaged provider does not register TestFlow", commands.stream()
            .anyMatch(command -> command.getClass().getName().equals("io.karatelabs.ext.max.TestFlowCommand")));
      }
   }

   String runCli(int expectedExit, String... arguments) throws Exception {
      Path work = Files.createTempDirectory(path.getParent(), "distribution-contract-");
      Process process = null;
      try {
         List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(),
            "-Duser.home=" + work, "-jar", path.toString(), "test-flow"));
         command.addAll(List.of(arguments));
         ProcessBuilder builder = new ProcessBuilder(command).directory(work.toFile()).redirectErrorStream(true);
         builder.environment().clear();
         process = builder.start();
         Process child = process;
         var reader = java.util.concurrent.Executors.newSingleThreadExecutor();
         try {
            var output = reader.submit(() -> {
               try (var input = child.getInputStream()) { return input.readNBytes(65537); }
            });
            assertTrue("CLI " + arguments[0] + " timed out", process.waitFor(30, TimeUnit.SECONDS));
            byte[] captured = output.get(5, TimeUnit.SECONDS);
            assertTrue("CLI output exceeds 64 KiB", captured.length <= 65536);
            String operation = "--help".equals(arguments[0]) ? "help" : arguments[0];
            Files.write(path.getParent().resolve("distribution-contract-" + operation + ".log"), captured);
            String text = new String(captured, StandardCharsets.UTF_8);
            assertEquals("CLI " + operation + ":\n" + text, expectedExit, process.exitValue());
            assertFalse("unexpected flow in CLI working directory", Files.exists(work.resolve("test-flows")));
            return text;
         } finally { reader.shutdownNow(); }
      } finally {
         if (process != null && process.isAlive()) {
            process.destroy();
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly();
            assertTrue("CLI help process did not settle", process.waitFor(5, TimeUnit.SECONDS));
         }
         try (var files = Files.walk(work)) {
            for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
         }
      }
   }

   /** Copies only this trusted build, capped at 256 MiB expanded, into an isolated target fixture. */
   Path omitting(String omitted) throws IOException {
      assertNotNull("negative omission must exist in the real JAR", jar.getJarEntry(omitted));
      Path fixture = Files.createTempFile(path.getParent(), "distribution-negative-", ".jar");
      long total = 0;
      try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(fixture))) {
         var entries = jar.entries();
         while (entries.hasMoreElements()) {
            JarEntry entry = entries.nextElement();
            if (entry.getName().equals(omitted)) continue;
            total += Math.max(0, entry.getSize());
            assertTrue("negative fixture expansion exceeds bound", total <= 256L * 1024 * 1024);
            output.putNextEntry(new JarEntry(entry.getName()));
            try (var input = jar.getInputStream(entry)) { input.transferTo(output); }
            output.closeEntry();
         }
      } catch (Throwable failure) { Files.deleteIfExists(fixture); throw failure; }
      return fixture;
   }
   @Override public void close() throws IOException { jar.close(); }
}
