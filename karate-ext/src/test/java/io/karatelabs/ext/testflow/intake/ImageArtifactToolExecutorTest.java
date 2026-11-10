package io.karatelabs.ext.testflow.intake;

import io.karatelabs.ext.agent.runtime.JavaScriptExecutor;
import io.karatelabs.ext.agent.runtime.ToolExecutor;
import io.karatelabs.ext.agent.runtime.ToolResult;
import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ImageArtifactToolExecutorTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;
   private Workspace workspace;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("project").toPath();
      workspace = Workspace.create(projectRoot, "flow-1");
      ImageFixtures.writeBytes(projectRoot, "docs/images/home.png", ImageFixtures.PNG);
   }

   @Test
   public void inspectReturnsActualPngArtifactAndRecordsDigest() throws Exception {
      EvidenceManifest manifest = ImageFixtures.manifest("flow-1",
         ImageFixtures.pendingPng("EV-001", "docs/images/home.png", 3));
      JavaScriptExecutor delegate = new JavaScriptExecutor();
      PrototypeImageToolkit images = new PrototypeImageToolkit(manifest, workspace);
      ImageInspectionLedger ledger = new ImageInspectionLedger(workspace);
      ImageArtifactToolExecutor executor = new ImageArtifactToolExecutor(delegate, images, ledger);
      images.bindings().forEach(executor::a);
      ToolResult result = executor.a("Doc.inspectImage('EV-001')");
      assertEquals(1, result.artifacts().size());
      assertArrayEquals(ImageFixtures.PNG, result.artifacts().get(0).b());
      assertEquals("image/png", result.artifacts().get(0).e());
      assertTrue(ledger.inspected("EV-001", ImageFixtures.PNG_SHA256));
   }

   @Test
   public void writingInspectedWithoutCallingImageChannelDoesNotPass() throws Exception {
      ImageFixtures.writeForgedLedger(workspace, "EV-001", "inspected");
      assertFalse(new ImageInspectionLedger(workspace).hasDeliveredArtifact("EV-001"));
   }

   @Test
   public void inspectStatusDoesNotExposeTheManifestDigestOrPath() throws Exception {
      EvidenceManifest manifest = ImageFixtures.manifest("flow-1",
         ImageFixtures.pendingPng("EV-001", "docs/images/home.png", 3));
      PrototypeImageToolkit images = new PrototypeImageToolkit(manifest, workspace);
      ImageInspectionLedger ledger = new ImageInspectionLedger(workspace);
      ImageArtifactToolExecutor executor = new ImageArtifactToolExecutor(new JavaScriptExecutor(),
         images, ledger);
      images.bindings().forEach(executor::a);

      ToolResult result = executor.a("Doc.inspectImage('EV-001')");

      Map<?, ?> status = (Map<?, ?>) result.value();
      assertEquals("EV-001", status.get("evidenceId"));
      assertEquals("queued", status.get("state"));
      assertFalse(status.containsKey("sha256"));
      String rendered = String.valueOf(status);
      assertFalse(rendered.contains(ImageFixtures.PNG_SHA256));
      assertFalse(rendered.contains("docs/images/home.png"));
   }

   @Test
   public void ledgerRequiresExactRunAndIterationProof() throws Exception {
      ImageInspectionLedger ledger = new ImageInspectionLedger(workspace);
      ledger.recordDelivered("EV-001", ImageFixtures.PNG_SHA256, "image/png",
         ImageFixtures.PNG.length, "run-a", 1);

      assertTrue(ledger.inspectedInRun("EV-001", ImageFixtures.PNG_SHA256, "run-a", 1));
      assertFalse(ledger.inspectedInRun("EV-001", ImageFixtures.PNG_SHA256, "run-b", 1));
      assertFalse(ledger.inspectedInRun("EV-001", ImageFixtures.PNG_SHA256, "run-a", 2));

      ledger.recordDelivered("EV-001", ImageFixtures.PNG_SHA256, "image/png",
         ImageFixtures.PNG.length, "run-b", 1);
      assertTrue(ledger.inspectedInRun("EV-001", ImageFixtures.PNG_SHA256, "run-b", 1));
      assertTrue(ledger.inspectedInRun("EV-001", ImageFixtures.PNG_SHA256, "run-a", 1));
   }

   @Test
   public void jpegEvidenceKeepsActualMediaTypeAndBytes() throws Exception {
      ImageFixtures.writeBytes(projectRoot, "docs/images/detail.jpeg", ImageFixtures.JPEG);
      EvidenceManifest manifest = ImageFixtures.manifest("flow-1",
         ImageFixtures.pendingJpeg("EV-002", "docs/images/detail.jpeg", 4));
      PrototypeImageToolkit images = new PrototypeImageToolkit(manifest, workspace);
      ImageInspectionLedger ledger = new ImageInspectionLedger(workspace);
      ImageArtifactToolExecutor executor = new ImageArtifactToolExecutor(new JavaScriptExecutor(),
         images, ledger);
      images.bindings().forEach(executor::a);

      ToolResult result = executor.a("Doc.inspectImage('EV-002')");

      assertEquals(1, result.artifacts().size());
      assertArrayEquals(ImageFixtures.JPEG, result.artifacts().get(0).b());
      assertEquals("image/jpeg", result.artifacts().get(0).e());
      assertTrue(ledger.inspected("EV-002", ImageFixtures.JPEG_SHA256));
   }

   @Test
   public void multipleQueuedImagesProduceOneArtifactPerEvidenceInOrder() throws Exception {
      ImageFixtures.writeBytes(projectRoot, "docs/images/detail.jpeg", ImageFixtures.JPEG);
      EvidenceManifest manifest = ImageFixtures.manifest("flow-1",
         ImageFixtures.pendingPng("EV-001", "docs/images/home.png", 3),
         ImageFixtures.pendingJpeg("EV-002", "docs/images/detail.jpeg", 4));
      PrototypeImageToolkit images = new PrototypeImageToolkit(manifest, workspace);
      ImageInspectionLedger ledger = new ImageInspectionLedger(workspace);
      ImageArtifactToolExecutor executor = new ImageArtifactToolExecutor(new JavaScriptExecutor(),
         images, ledger);
      images.bindings().forEach(executor::a);

      ToolResult result = executor.a(
         "Doc.inspectImage('EV-001'); Doc.inspectImage('EV-002')");

      assertEquals(2, result.artifacts().size());
      assertArrayEquals(ImageFixtures.PNG, result.artifacts().get(0).b());
      assertEquals("image/png", result.artifacts().get(0).e());
      assertArrayEquals(ImageFixtures.JPEG, result.artifacts().get(1).b());
      assertEquals("image/jpeg", result.artifacts().get(1).e());
      assertTrue(ledger.inspected("EV-001", ImageFixtures.PNG_SHA256));
      assertTrue(ledger.inspected("EV-002", ImageFixtures.JPEG_SHA256));
   }

   @Test
   public void gapEvidenceCannotBeDeliveredAsInspected() throws Exception {
      EvidenceManifest manifest = ImageFixtures.manifest("flow-1",
         ImageFixtures.remotePng("EV-REMOTE-001", 3));
      PrototypeImageToolkit images = new PrototypeImageToolkit(manifest, workspace);
      ImageInspectionLedger ledger = new ImageInspectionLedger(workspace);
      ImageArtifactToolExecutor executor = new ImageArtifactToolExecutor(new JavaScriptExecutor(),
         images, ledger);
      images.bindings().forEach(executor::a);

      ToolResult result = executor.a("Doc.inspectImage('EV-REMOTE-001')");

      assertTrue(result.artifacts().isEmpty());
      assertFalse(ledger.hasDeliveredArtifact("EV-REMOTE-001"));
      assertNotNull(result.value());
   }

   @Test
   public void tamperedBytesAreNotDeliveredOrRecorded() throws Exception {
      EvidenceManifest manifest = ImageFixtures.manifest("flow-1",
         ImageFixtures.pendingPng("EV-001", "docs/images/home.png", 3));
      PrototypeImageToolkit images = new PrototypeImageToolkit(manifest, workspace);
      ImageInspectionLedger ledger = new ImageInspectionLedger(workspace);
      ImageArtifactToolExecutor executor = new ImageArtifactToolExecutor(new JavaScriptExecutor(),
         images, ledger);
      images.bindings().forEach(executor::a);
      Files.write(projectRoot.resolve("docs/images/home.png"), IntakeFixtures.png(5, 5));

      try {
         executor.a("Doc.inspectImage('EV-001')");
         fail("tampered image bytes must be rejected after the manifest digest was recorded");
      } catch (ToolExecutor.ToolExecutionException expected) {
         assertTrue(expected.getMessage().contains("digest"));
      }
      assertFalse(ledger.hasDeliveredArtifact("EV-001"));
   }

   @Test
   public void escapingEvidencePathIsRejected() throws Exception {
      EvidenceManifest manifest = ImageFixtures.manifest("flow-1",
         ImageFixtures.pendingPng("EV-001", "docs/../../outside.png", 3));
      PrototypeImageToolkit images = new PrototypeImageToolkit(manifest, workspace);
      ImageInspectionLedger ledger = new ImageInspectionLedger(workspace);
      ImageArtifactToolExecutor executor = new ImageArtifactToolExecutor(new JavaScriptExecutor(),
         images, ledger);
      images.bindings().forEach(executor::a);

      try {
         executor.a("Doc.inspectImage('EV-001')");
         fail("an evidence path escaping the project must never be read");
      } catch (ToolExecutor.ToolExecutionException expected) {
         assertTrue(expected.getMessage().toLowerCase().contains("path"));
      }
      assertFalse(ledger.hasDeliveredArtifact("EV-001"));
   }
}
