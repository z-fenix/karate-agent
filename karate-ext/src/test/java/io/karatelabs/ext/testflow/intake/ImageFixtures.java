package io.karatelabs.ext.testflow.intake;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Image evidence fixtures shared by the artifact-delivery tests. Image bytes are generated from
 * headers so the tests never depend on binary blobs committed to the repository.
 */
public final class ImageFixtures {

   public static final byte[] PNG = IntakeFixtures.png(2, 2);
   public static final String PNG_SHA256 = Sha256.a(PNG);
   public static final byte[] JPEG = IntakeFixtures.jpeg(3, 4);
   public static final String JPEG_SHA256 = Sha256.a(JPEG);

   private ImageFixtures() {
   }

   public static EvidenceManifest manifest(String flowId, EvidenceReference... evidence) {
      return new EvidenceManifest(EvidenceManifest.SCHEMA, flowId, List.of(evidence));
   }

   public static EvidenceReference pendingPng(String evidenceId, String resolvedPath, int line) {
      return pending(evidenceId, resolvedPath, line, "images/home.png", "home", "image/png", PNG);
   }

   public static EvidenceReference pendingJpeg(String evidenceId, String resolvedPath, int line) {
      return pending(evidenceId, resolvedPath, line, "images/detail.jpeg", "detail",
         "image/jpeg", JPEG);
   }

   public static EvidenceReference remotePng(String evidenceId, int line) {
      return new EvidenceReference(evidenceId, EvidenceReference.State.REMOTE,
         "docs/prototype.md", line, "Home", "remote", "https://example.invalid/remote.png",
         null, true, "image/png", null, null, null, null, "remote images are never fetched");
   }

   private static EvidenceReference pending(String evidenceId, String resolvedPath, int line,
                                            String reference, String altText, String mediaType,
                                            byte[] bytes) {
      return new EvidenceReference(evidenceId, EvidenceReference.State.PENDING_INSPECTION,
         "docs/prototype.md", line, "Home", altText, reference, resolvedPath, false,
         mediaType, Sha256.a(bytes), (long) bytes.length, 2, 2, null);
   }

   public static Path writeBytes(Path root, String relative, byte[] bytes) {
      Path target = root.resolve(relative);
      try {
         Files.createDirectories(target.getParent());
         Files.write(target, bytes);
         return target;
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   /**
    * Writes a ledger that only claims the {@code inspected} state. The real ledger requires
    * delivery proof written after an image artifact was attached to a tool result or provider
    * request, so this must never satisfy {@code hasDeliveredArtifact} or {@code inspected}.
    */
   public static void writeForgedLedger(Workspace workspace, String evidenceId, String state) {
      Map<String, Object> forged = new LinkedHashMap<>();
      forged.put("evidenceId", evidenceId);
      forged.put("state", state);
      forged.put("sha256", PNG_SHA256);
      Map<String, Object> ledger = new LinkedHashMap<>();
      ledger.put("schema", ImageInspectionLedger.SCHEMA);
      ledger.put("flowId", workspace.flowId());
      ledger.put("deliveries", List.of(forged));
      String json = Json.of(ledger).toStringPretty() + "\n";
      writeBytes(workspace.root(), ImageInspectionLedger.LEDGER_PATH,
         json.getBytes(StandardCharsets.UTF_8));
   }
}
