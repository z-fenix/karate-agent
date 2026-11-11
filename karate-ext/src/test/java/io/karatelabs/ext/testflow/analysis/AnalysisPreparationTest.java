package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.ext.testflow.analysis.log.LogAnalysisWorkflow;
import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.file.*;
import java.util.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class AnalysisPreparationTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   @Test public void preparedLogCannotBePersistedWithADifferentRequestEnvelope() throws Exception {
      Path root = temp.newFolder().toPath();
      AnalysisFixtures.install(root);
      var prepared = LogAnalysisWorkflow.prepare(AnalysisFixtures.standaloneLogRequest("mismatch"));
      Map<String,Object> changed = new LinkedHashMap<>(prepared.request().inputs());
      changed.put("environment", "different-target");
      AnalysisRequest inconsistent = new AnalysisRequest("mismatch", AnalysisKind.LOG, changed,
         prepared.request().triggerOrigin(), null);
      assertThrows(IllegalArgumentException.class, () -> new AuxiliaryAnalysisService(root).analyze(inconsistent, prepared.projection()));
      try (var paths = Files.walk(Workspace.open(root, "mismatch").root())) {
         assertFalse(paths.anyMatch(p -> p.getFileName().toString().equals("report.json")));
      }
   }

   @Test public void tightenedInputPolicyRejectsSqlBeforeAnyPreparationOrPersistence() {
      var limits = new io.karatelabs.ext.testflow.core.ArtifactLimits(10,100,100,1000,10,128,2);
      assertThrows(IllegalArgumentException.class, () -> io.karatelabs.ext.testflow.analysis.sql.SqlAnalysisWorkflow.prepare(
         new AnalysisRequest("tiny", AnalysisKind.SQL, Map.of("raw_sql", "SELECT " + "x".repeat(200)),
            AnalysisEnvelope.TRIGGER_USER_SUPPLIED, null, limits)));
   }

   @Test public void arbitraryProjectionCannotMintPreparedAuthorityByCopyingABindingDigest() throws Exception {
      Path root=temp.newFolder().toPath();AnalysisFixtures.install(root);
      var prepared=LogAnalysisWorkflow.prepare(AnalysisFixtures.standaloneLogRequest("spoof"));
      var forged=new AuxiliaryAnalysisService.Projection() {
         public String requestBinding() { return prepared.request().bindingDigest(); }
         public Map<String,Object> documentFields() { return prepared.projection().documentFields(); }
         public void appendMarkdown(StringBuilder out) { out.append("forged semantic verdict"); }
      };
      assertThrows(IllegalArgumentException.class,()->new AuxiliaryAnalysisService(root).analyze(prepared.request(),forged));
   }

   @Test public void numericInputCannotBypassTheSerializedByteBudget() {
      var limits = new io.karatelabs.ext.testflow.core.ArtifactLimits(10,100,100,1000,10,128,2);
      assertThrows(IllegalArgumentException.class, () -> new AnalysisRequest("numeric", AnalysisKind.SQL,
         Map.of("number", new java.math.BigInteger("9".repeat(1000))),
         AnalysisEnvelope.TRIGGER_USER_SUPPLIED, null, limits));
   }

   @Test public void excessiveInputNestingIsRejectedBeforeJsonCopyOrPreparation() {
      Object value = "inert";
      for (int i=0;i<100;i++) value = List.of(value);
      Map<String,Object> inputs = Map.of("nested", value);
      assertThrows(IllegalArgumentException.class, () -> new AnalysisRequest("deep", AnalysisKind.SQL,
         inputs, AnalysisEnvelope.TRIGGER_USER_SUPPLIED, null));
   }

   @Test public void validationFailureDoesNotLeaveRenderedMarkdownBehind() throws Exception {
      Path root = temp.newFolder().toPath();
      AnalysisFixtures.install(root);
      AnalysisRequest request = AnalysisFixtures.standaloneLogRequest("orphan");
      var projection = new AuxiliaryAnalysisService.Projection() {
         public Map<String,Object> documentFields() { return Map.of("log", Map.of()); }
         public void appendMarkdown(StringBuilder out) { out.append("rendered but invalid"); }
      };
      assertThrows(RuntimeException.class, () -> new AuxiliaryAnalysisService(root).analyze(request, projection));
      try (var paths = Files.walk(Workspace.open(root, "orphan").root())) {
         assertFalse("failed validation must clean owned markdown", paths.anyMatch(p -> p.getFileName().toString().equals("report.md")));
      }
   }
}
