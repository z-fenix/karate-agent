package io.karatelabs.ext.testflow.release;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.e2e.AcceptanceSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.Test;
import static org.junit.Assert.*;

/** Release checks require a preceding offline agent package, never a source-classpath fallback. */
public class DistributionContractTest {
   private static final String PROVIDER = "io.karatelabs.ext.max.MaxCliCommandProvider";

   // Catches shade resource exclusions, lost catalog entries, broken closure and content corruption.
   @Test public void packagedClasspathContainsAllQaResources() throws Exception {
      try (DistributionJar agent = DistributionJar.locateBuiltAgent()) {
         DistributionJar.Resources resources = agent.verifyResources();
         assertEquals(30, resources.skills());
         assertTrue(resources.assets() >= 169);
         System.out.println("Distribution resources: " + resources);
      }
   }

   // Descriptor text alone would miss missing provider classes or their runtime dependencies.
   @Test public void packagedServiceLoaderInstantiatesTheTestFlowCommand() throws Exception {
      try (DistributionJar agent = DistributionJar.locateBuiltAgent()) {
         assertTrue(agent.serviceProviders().contains(PROVIDER));
         agent.verifyLoadedProvider();
      }
   }

   // Exercises the real shaded entry point, not picocli on Maven's test classpath.
   @Test public void launchedJarOffersAllRequiredOperationsWithoutStartingAFlow() throws Exception {
      try (DistributionJar agent = DistributionJar.locateBuiltAgent()) {
         String help = agent.runCli(0, "--help");
         for (String operation : List.of("start", "status", "resolve", "approve", "revise",
               "review", "resume", "analyze", "export")) {
            assertTrue("missing operation: " + operation + "\n" + help,
               java.util.regex.Pattern.compile("\\b" + operation + "\\b").matcher(help).find());
         }
         assertTrue(help, help.contains("Usage:") && help.contains("test-flow"));
         assertTrue(help, help.contains("--expected-digest") && help.contains("--select-case"));
         System.out.println("Distribution help: exit 0; required operations present");
      }
   }

   @Test public void packagedExportPreservesCompletedFlowReport() throws Exception {
      try (DistributionJar agent = DistributionJar.locateBuiltAgent()) {
         var workspace = AcceptanceSupport.completedApiFlowForExport();
         Path reports = workspace.resolve("reports");
         ExportedReport first = ExportedReport.read(reports);
         assertEquals("FAIL", first.verdict());
         assertEquals(2, first.tests());
         assertEquals(1, first.failures());
         assertEquals(0, first.errors());
         assertEquals(0, first.skipped());

         // Preserve the first publication and require fresh files at the same destination.
         // The native ownership manifest includes the output directory in its header.
         Path firstExport = Files.createDirectory(workspace.projectRoot().getParent().resolve("first-export"));
         Files.move(reports.resolve("test-report.json"), firstExport.resolve("test-report.json"));
         Files.move(reports.resolve("karate/junit.xml"), firstExport.resolve("junit.xml"));
         Files.move(reports.resolve("karate/native"), firstExport.resolve("native"));
         // A complete report with a product failure exits 1; an integrity error exits 3.
         String response = agent.runCli(1, "export", workspace.flowId(), "--root",
            workspace.projectRoot().toString(), "--output-dir", "reports");
         var result = (Map<?, ?>) Json.parseStrict(response);
         assertEquals(workspace.flowId(), result.get("flowId"));
         assertEquals("reports", result.get("outputDir"));
         assertEquals(first.verdict(), result.get("testVerdict"));
         assertEquals(List.of(), result.get("integrityIssues"));
         assertEquals(first, ExportedReport.read(reports));
      }
   }

   private record ExportedReport(String verdict, int tests, int failures, int errors, int skipped,
                                 Map<String, String> nativeFiles) {
      static ExportedReport read(Path reports) throws Exception {
         var report = (Map<?, ?>) Json.parseStrict(Files.readString(reports.resolve("test-report.json")));
         assertEquals(List.of(), report.get("integrityIssues"));
         var junit = DistributionJar.xmlRoot(reports.resolve("karate/junit.xml"));
         assertEquals("testsuite", junit.getTagName());
         Path nativeRoot = reports.resolve("karate/native");
         Map<String, String> files = new TreeMap<>();
         boolean linkedPrism = false;
         try (var paths = Files.walk(nativeRoot)) {
            for (Path file : paths.filter(Files::isRegularFile).toList()) {
               files.put(nativeRoot.relativize(file).toString(), Sha256.a(Files.readAllBytes(file)));
               if ("feature-html".equals(file.getParent().getFileName().toString())
                     && Files.readString(file).contains("../res/prism.min.js")) {
                  assertTrue("missing native page dependency", Files.isRegularFile(file.resolveSibling("../res/prism.min.js")));
                  linkedPrism = true;
               }
            }
         }
         assertTrue("expected a feature report linked to the native Prism resource", linkedPrism);
         return new ExportedReport((String) report.get("testVerdict"), Integer.parseInt(junit.getAttribute("tests")),
            Integer.parseInt(junit.getAttribute("failures")), Integer.parseInt(junit.getAttribute("errors")),
            Integer.parseInt(junit.getAttribute("skipped")), files);
      }
   }

   @Test public void missingViewerFixtureIsRejectedByTheSameResourceContract() throws Exception {
      try (DistributionJar agent = DistributionJar.locateBuiltAgent()) {
         Path fixture = agent.omitting("META-INF/karate/test-flow/viewer/design-report.html");
         try (DistributionJar negative = new DistributionJar(fixture)) {
            AssertionError error = assertThrows(AssertionError.class, negative::verifyResources);
            assertTrue(error.getMessage(), error.getMessage().contains("viewer/design-report.html"));
            System.out.println("Negative missing resource rejected: " + error.getMessage());
         } finally { Files.delete(fixture); }
      }
   }

   @Test public void missingServiceDescriptorFixtureIsRejected() throws Exception {
      try (DistributionJar agent = DistributionJar.locateBuiltAgent()) {
         Path fixture = agent.omitting(DistributionJar.SERVICE);
         try (DistributionJar negative = new DistributionJar(fixture)) {
            AssertionError error = assertThrows(AssertionError.class, negative::verifyLoadedProvider);
            assertTrue(error.getMessage(), error.getMessage().contains("provider"));
            System.out.println("Negative missing provider rejected: " + error.getMessage());
         } finally { Files.delete(fixture); }
      }
   }

   @Test public void descriptorWithMissingProviderClassCannotUseMavenClasspath() throws Exception {
      try (DistributionJar agent = DistributionJar.locateBuiltAgent()) {
         Path fixture = agent.omitting(PROVIDER.replace('.', '/') + ".class");
         try (DistributionJar negative = new DistributionJar(fixture)) {
            assertTrue(negative.serviceProviders().contains(PROVIDER));
            java.util.ServiceConfigurationError error = assertThrows(
               java.util.ServiceConfigurationError.class, negative::verifyLoadedProvider);
            assertTrue(error.getMessage(), error.getMessage().contains(PROVIDER));
            System.out.println("Negative missing provider class rejected: " + error.getMessage());
         } finally { Files.delete(fixture); }
      }
   }

   @Test public void originalUnshadedJarIsNotAcceptedAsTheDistribution() throws Exception {
      try (DistributionJar agent = DistributionJar.locateBuiltAgent()) {
         Path original = agent.path().resolveSibling("original-" + agent.path().getFileName());
         assertTrue("package must also produce the original unshaded artifact", Files.isRegularFile(original));
         try (DistributionJar unshaded = new DistributionJar(original)) {
            AssertionError error = assertThrows(AssertionError.class, unshaded::verifyShadedIdentity);
            assertTrue(error.getMessage(), error.getMessage().contains("shaded"));
         }
      }
   }
}
