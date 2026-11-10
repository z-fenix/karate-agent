package io.karatelabs.ext.testflow.intake;

import io.karatelabs.ext.agent.runtime.AgentArtifact;
import io.karatelabs.ext.common.MaxPaths;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.js.JavaInvokable;
import io.karatelabs.js.SimpleObject;
import io.karatelabs.js.Terms;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Restricted JavaScript-facing view of the evidence manifest.
 *
 * <p>{@code Doc.inspectImage(evidenceId)} only queues a request. The actual file bytes are read
 * later, confined to the project root and verified against the manifest digest and media type,
 * when a delivery consumer (the tool wrapper or a provider request) asks for queued artifacts.
 * A gap state is never queued, so a remote/missing/unsupported image cannot be presented to the
 * model as if it had been inspected.</p>
 */
public final class PrototypeImageToolkit {

   private final EvidenceManifest manifest;
   private final Workspace workspace;
   private final Set<String> queued = new LinkedHashSet<>();
   private final SimpleObject doc;

   public PrototypeImageToolkit(EvidenceManifest manifest, Workspace workspace) {
      this.manifest = Objects.requireNonNull(manifest, "manifest");
      this.workspace = Objects.requireNonNull(workspace, "workspace");
      this.doc = new SimpleObject() {
         @Override
         public Object jsGet(String name) {
            if ("inspectImage".equals(name)) {
               return (JavaInvokable) args -> inspectImage(
                  args.length > 0 && args[0] != null ? String.valueOf(args[0]) : null);
            }
            return Terms.UNDEFINED;
         }

         @Override
         public Collection<String> jsKeys() {
            return List.of("inspectImage");
         }
      };
   }

   public EvidenceManifest manifest() {
      return manifest;
   }

   public Map<String, Object> bindings() {
      return Map.of("Doc", doc);
   }

   /**
    * Validates the evidence's disposition and queues a delivery request. It never reads image
    * bytes and never records inspection; that happens only after an artifact is attached.
    */
   public Map<String, Object> inspectImage(String evidenceId) {
      if (evidenceId == null || evidenceId.isBlank()) {
         return rejected(null, "evidenceId is required");
      }
      EvidenceReference reference = manifest.byId(evidenceId);
      if (reference == null) {
         return rejected(evidenceId, "unknown evidence id");
      }
      if (reference.state() != EvidenceReference.State.PENDING_INSPECTION
         && reference.state() != EvidenceReference.State.INSPECTED) {
         return rejected(evidenceId, "evidence " + evidenceId + " is " + reference.state().wire()
            + " and cannot be delivered as inspected");
      }
      if (reference.mediaType() == null
         || (!"image/png".equals(reference.mediaType()) && !"image/jpeg".equals(reference.mediaType()))
         || reference.sha256() == null
         || reference.resolvedPath() == null
         || reference.resolvedPath().isBlank()) {
         return rejected(evidenceId, "evidence " + evidenceId
            + " has no readable PNG/JPEG reference in the manifest");
      }
      synchronized (queued) {
         queued.add(evidenceId);
      }
      Map<String, Object> status = new LinkedHashMap<>();
      status.put("evidenceId", evidenceId);
      status.put("state", "queued");
      status.put("mediaType", reference.mediaType());
      status.put("size", reference.size());
      status.put("width", reference.width());
      status.put("height", reference.height());
      return status;
   }

   /**
    * Reads and verifies every queued image, returning real bytes wrapped in an
    * {@link AgentArtifact} with the actual media type. The caller must only record delivery after
    * these artifacts have been attached to a tool result or the next provider request.
    */
   public List<Delivery> drainDeliveries() {
      List<String> ids;
      synchronized (queued) {
         ids = new ArrayList<>(queued);
         queued.clear();
      }
      List<Delivery> deliveries = new ArrayList<>(ids.size());
      for (String evidenceId : ids) {
         deliveries.add(loadDelivery(evidenceId));
      }
      return List.copyOf(deliveries);
   }

   public void discardQueued() {
      synchronized (queued) {
         queued.clear();
      }
   }

   private Delivery loadDelivery(String evidenceId) {
      EvidenceReference reference = manifest.byId(evidenceId);
      if (reference == null) {
         throw new IllegalStateException("unknown evidence id: " + evidenceId);
      }
      if (reference.state() != EvidenceReference.State.PENDING_INSPECTION
         && reference.state() != EvidenceReference.State.INSPECTED) {
         throw new IllegalStateException("evidence " + evidenceId + " is "
            + reference.state().wire() + " and cannot be delivered");
      }
      Path path;
      try {
         path = MaxPaths.resolveSandboxed(workspace.projectRoot(), reference.resolvedPath());
      } catch (RuntimeException e) {
         throw new IllegalStateException("image evidence path rejected for " + evidenceId + ": "
            + e.getMessage(), e);
      }
      if (!Files.isRegularFile(path)) {
         throw new IllegalStateException("image evidence is not a regular file: " + evidenceId);
      }
      byte[] bytes;
      try {
         bytes = Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read image evidence: " + evidenceId, e);
      }
      if (reference.size() != null && bytes.length != reference.size()) {
         throw new IllegalStateException("image evidence size mismatch for " + evidenceId
            + ": expected " + reference.size() + " but read " + bytes.length);
      }
      String sha256 = Sha256.a(bytes);
      if (!sha256.equals(reference.sha256())) {
         throw new IllegalStateException("image evidence digest mismatch for " + evidenceId
            + ": expected " + reference.sha256() + " but read " + sha256);
      }
      String mediaType = detectMediaType(bytes);
      if (mediaType == null || !mediaType.equals(reference.mediaType())) {
         throw new IllegalStateException("image evidence media type mismatch for " + evidenceId
            + ": expected " + reference.mediaType() + " but read " + mediaType);
      }
      String label = "evidence " + evidenceId
         + (reference.altText() == null || reference.altText().isBlank()
            ? "" : " — " + reference.altText());
      AgentArtifact artifact = AgentArtifact.a(bytes, mediaType, label);
      return new Delivery(evidenceId, sha256, mediaType, bytes.length, artifact);
   }

   private static String detectMediaType(byte[] bytes) {
      if (bytes.length >= 8
         && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G'
         && (bytes[4] & 0xFF) == 0x0D && (bytes[5] & 0xFF) == 0x0A
         && (bytes[6] & 0xFF) == 0x1A && (bytes[7] & 0xFF) == 0x0A) {
         return "image/png";
      }
      if (bytes.length >= 3
         && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8
         && (bytes[2] & 0xFF) == 0xFF) {
         return "image/jpeg";
      }
      return null;
   }

   private static Map<String, Object> rejected(String evidenceId, String error) {
      Map<String, Object> status = new LinkedHashMap<>();
      status.put("evidenceId", evidenceId);
      status.put("state", "rejected");
      status.put("error", error);
      return status;
   }

   /**
    * One verified image waiting to be attached to a tool result or provider request.
    */
   public record Delivery(String evidenceId, String sha256, String mediaType, long size,
                          AgentArtifact artifact) {
   }
}
