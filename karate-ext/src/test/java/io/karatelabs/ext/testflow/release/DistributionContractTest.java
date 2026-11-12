package io.karatelabs.ext.testflow.release;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
         String help = agent.help();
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
