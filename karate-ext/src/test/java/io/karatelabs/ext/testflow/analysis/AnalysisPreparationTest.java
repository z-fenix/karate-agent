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

   @Test public void customNumericSerializersAreRejectedBeforeAnyUserMethod() {
      var limits = new io.karatelabs.ext.testflow.core.ArtifactLimits(10,100,100,1000,10,128,2);
      var calls = new java.util.concurrent.atomic.AtomicInteger();
      for (Number number : List.of(new CustomInteger(calls),new CustomDecimal(calls))) {
         assertThrows(IllegalArgumentException.class, () -> {
            var request = new AnalysisRequest("custom-number",AnalysisKind.SQL,
               Map.of("raw_sql","select 1", "number",number),AnalysisEnvelope.TRIGGER_USER_SUPPLIED,null,limits);
            request.bindingDigest();
            io.karatelabs.ext.testflow.analysis.sql.SqlAnalysisWorkflow.prepare(request);
         });
      }
      assertEquals("custom numeric methods/serializers must never be invoked",0,calls.get());
      var trusted = new AnalysisRequest("trusted-number",AnalysisKind.SQL,
         Map.of("number",java.math.BigInteger.ONE,"decimal",java.math.BigDecimal.ONE),
         AnalysisEnvelope.TRIGGER_USER_SUPPLIED,null,limits);
      assertEquals(trusted.bindingDigest(),trusted.bindingDigest());
   }

   private static final class CustomInteger extends java.math.BigInteger implements net.minidev.json.JSONAware {
      private final java.util.concurrent.atomic.AtomicInteger calls;
      CustomInteger(java.util.concurrent.atomic.AtomicInteger calls) { super("1");this.calls=calls; }
      @Override public int bitLength() { calls.incrementAndGet();return 1; }
      @Override public String toString() { calls.incrementAndGet();return "9".repeat(1000); }
      @Override public String toJSONString() { return toString(); }
   }
   private static final class CustomDecimal extends java.math.BigDecimal implements net.minidev.json.JSONStreamAware {
      private final java.util.concurrent.atomic.AtomicInteger calls;
      CustomDecimal(java.util.concurrent.atomic.AtomicInteger calls) { super("1");this.calls=calls; }
      @Override public java.math.BigInteger unscaledValue() { calls.incrementAndGet();return java.math.BigInteger.ONE; }
      @Override public String toString() { return Integer.toString(calls.incrementAndGet())+"9".repeat(1000); }
      @Override public void writeJSONString(Appendable out) throws java.io.IOException { out.append(toString()); }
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

   @Test public void ownerPreparedDocumentValidationFailureLeavesNoPublishedMarkdown() throws Exception {
      Path root=temp.newFolder().toPath(); AnalysisFixtures.install(root);
      var original=AnalysisFixtures.standaloneLogRequest("document-orphan");
      Map<String,Object> inputs=new LinkedHashMap<>(original.inputs());
      List<Object> refs=new ArrayList<>((List<?>)inputs.get("evidenceRefs"));
      refs.add(Map.of("ref","external.log","origin","user_supplied","sha256",""));
      inputs.put("evidenceRefs",refs);
      var prepared=LogAnalysisWorkflow.prepare(new AnalysisRequest(original.flowId(),AnalysisKind.LOG,inputs,
         original.triggerOrigin(),null));
      var failure=assertThrows(IllegalStateException.class,()->new AuxiliaryAnalysisService(root)
         .analyze(prepared.request(),prepared.projection()));
      assertTrue("must reach actual report document validation, not ownership/envelope rejection",
         Arrays.stream(failure.getStackTrace()).anyMatch(frame -> frame.getClassName().equals(AnalysisReport.class.getName())
            && frame.getMethodName().equals("validateDocument")));
      try(var paths=Files.walk(Workspace.open(root,original.flowId()).root())) {
         assertFalse("document validation failure must leave no orphan report files",
            paths.anyMatch(path -> Set.of("report.md","report.json").contains(path.getFileName().toString())));
      }
   }

   @Test public void unownedProjectionIsRejectedBeforePublishingMarkdown() throws Exception {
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
