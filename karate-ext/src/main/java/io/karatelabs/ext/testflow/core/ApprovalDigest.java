package io.karatelabs.ext.testflow.core;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.clarification.ClarificationReport;
import io.karatelabs.ext.testflow.intake.EvidenceManifest;
import io.karatelabs.ext.testflow.intake.ImageInspectionLedger;
import io.karatelabs.ext.testflow.intake.SourceManifest;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Canonical R definition digest.
 *
 * <p>The digest is computed only from definition content: the source and evidence manifests, the
 * requirements Markdown/normalized snapshot (including EARS acceptance criteria), the clarification
 * report with raw product answers/resolutions/basis, and the required-image disposition. It
 * deliberately excludes timestamps ({@code report_meta.generated_at}), approval ids, run ids and
 * every execution projection or future candidate-case artifact.</p>
 *
 * <p>{@link #definition()} is the immutable snapshot body. {@link #blockers()} contains only
 * definition-level blockers such as L0 or an image whose manifest claim has no trustworthy Task 3
 * delivery proof. Accepted P1/P2 risks, explicit exclusions and external approval metadata belong
 * to the approval record/snapshot, not to the definition digest.</p>
 */
public final class ApprovalDigest {

   public static final String DEFINITION_SCHEMA = "karate-test-flow-r-definition/v1";
   public static final String COMPLETED_SCHEMA = "karate-test-flow-approval/v1";
   public static final String REQUIREMENTS_SCHEMA = "karate-requirements/v1";

   private static final String SOURCE_PATH = "source/source-manifest.json";
   private static final String EVIDENCE_PATH = "source/evidence-manifest.json";
   private static final String CLARIFICATION_PATH = "clarification/clarification-report.json";
   private static final String LEDGER_PATH = "requirements/ledger.md";
   private static final String REQUIREMENTS_PATH = "requirements/requirements-snapshot.json";
   private static final Set<String> GAP_STATES = Set.of(
      "remote", "missing", "unsupported", "unreadable", "oversized");
   private static final Set<String> READABLE_STATES = Set.of(
      "pending_inspection", "inspected");

   private final String digest;
   private final Map<String, Object> definition;
   private final List<Map<String, Object>> evidenceDisposition;
   private final List<Map<String, Object>> provenance;
   private final List<String> blockers;

   private ApprovalDigest(String digest, Map<String, Object> definition,
                          List<Map<String, Object>> evidenceDisposition,
                          List<Map<String, Object>> provenance, List<String> blockers) {
      this.digest = digest;
      this.definition = definition;
      this.evidenceDisposition = evidenceDisposition;
      this.provenance = provenance;
      this.blockers = List.copyOf(blockers);
   }

   public static ApprovalDigest requirements(Workspace workspace) {
      return requirements(workspace, null);
   }

   /**
    * Computes the canonical R definition. An optional Prompt scope is included in the definition
    * before hashing, so the approved prompt/version/goals/samples are exactly the content the R
    * digest covers. A null scope leaves every existing digest unchanged.
    */
   public static ApprovalDigest requirements(Workspace workspace,
                                             PromptRequirementScope promptScope) {
      Objects.requireNonNull(workspace, "workspace");
      byte[] sourceBytes = readRequired(workspace, SOURCE_PATH);
      byte[] evidenceBytes = readRequired(workspace, EVIDENCE_PATH);
      byte[] reportBytes = readRequired(workspace, CLARIFICATION_PATH);
      byte[] ledgerBytes = readRequired(workspace, LEDGER_PATH);
      byte[] snapshotBytes = readRequired(workspace, REQUIREMENTS_PATH);

      Map<String, Object> sourceManifest = parseObject(sourceBytes, SOURCE_PATH);
      requireManifest(sourceManifest, SourceManifest.SCHEMA, workspace, SOURCE_PATH);
      Map<String, Object> evidenceManifest = parseObject(evidenceBytes, EVIDENCE_PATH);
      requireManifest(evidenceManifest, EvidenceManifest.SCHEMA, workspace, EVIDENCE_PATH);
      verifyOriginalReceipts(workspace, sourceManifest, evidenceManifest);

      ClarificationReport report;
      try {
         report = ClarificationReport.from(parseObject(reportBytes, CLARIFICATION_PATH));
      } catch (IllegalArgumentException e) {
         throw new IllegalStateException("clarification report violates the contract: "
            + e.getMessage(), e);
      }
      Map<String, Object> clarification = definitionClarification(report);
      byte[] clarificationBytes = canonicalJson(clarification)
         .getBytes(StandardCharsets.UTF_8);

      Map<String, Object> requirementsSnapshot = parseObject(snapshotBytes, REQUIREMENTS_PATH);
      Object schema = requirementsSnapshot.get("schema");
      if (!REQUIREMENTS_SCHEMA.equals(schema)) {
         throw new IllegalStateException("unsupported requirements snapshot schema: " + schema);
      }
      List<Map<String, Object>> requirements = maps(requirementsSnapshot.get("requirements"),
         REQUIREMENTS_PATH + ".requirements");
      boolean hasLeaf = hasLeafRequirement(requirements);

      List<String> blockers = new ArrayList<>();
      if (!hasLeaf || ledgerBytes.length == 0) {
         blockers.add("requirements-l0");
      }

      List<Map<String, Object>> disposition = evidenceDisposition(workspace, evidenceManifest,
         blockers);

      List<Map<String, Object>> artifacts = new ArrayList<>();
      artifacts.add(jsonArtifact(SOURCE_PATH, sourceManifest));
      artifacts.add(jsonArtifact(EVIDENCE_PATH, evidenceManifest));
      artifacts.add(canonicalArtifact(CLARIFICATION_PATH, clarificationBytes));
      artifacts.add(fileArtifact(LEDGER_PATH, ledgerBytes));
      artifacts.add(jsonArtifact(REQUIREMENTS_PATH, requirementsSnapshot));
      List<Map<String, Object>> provenance = List.of(
         fileArtifact(SOURCE_PATH, sourceBytes),
         fileArtifact(EVIDENCE_PATH, evidenceBytes),
         fileArtifact(CLARIFICATION_PATH, reportBytes),
         fileArtifact(LEDGER_PATH, ledgerBytes),
         fileArtifact(REQUIREMENTS_PATH, snapshotBytes));

      Map<String, Object> requirementsDefinition = new LinkedHashMap<>();
      requirementsDefinition.put("markdownPath", LEDGER_PATH);
      requirementsDefinition.put("markdownSha256", Sha256.a(ledgerBytes));
      requirementsDefinition.put("markdownSize", ledgerBytes.length);
      requirementsDefinition.put("snapshot", requirementsSnapshot);

      Map<String, Object> scope = new LinkedHashMap<>();
      scope.put("level", hasLeaf ? "L1" : "L0");
      scope.put("formalCases", 0);
      scope.put("candidateCasesReviewed", false);

      Map<String, Object> definition = new LinkedHashMap<>();
      definition.put("schema", DEFINITION_SCHEMA);
      definition.put("flowId", workspace.flowId());
      definition.put("sourceManifest", sourceManifest);
      definition.put("evidenceManifest", evidenceManifest);
      definition.put("clarification", clarification);
      definition.put("requirements", requirementsDefinition);
      definition.put("evidenceDisposition", disposition);
      definition.put("scope", scope);
      if (promptScope != null) {
         definition.put("promptScope", promptScope.toMap());
      }
      definition.put("artifacts", artifacts);

      String digest = Sha256.a(canonicalJson(definition));
      return new ApprovalDigest(digest, definition, disposition, provenance, blockers);
   }

   public String digest() {
      return digest;
   }

   public Map<String, Object> definition() {
      return definition;
   }

   public List<Map<String, Object>> evidenceDisposition() {
      return evidenceDisposition;
   }

   /**
    * Raw path/hash/size provenance for every definition component. It is stored in the immutable
    * approval snapshot for audit, but is intentionally not hashed into the definition digest (the
    * clarification file contains a generation timestamp).
    */
   public List<Map<String, Object>> provenance() {
      return provenance;
   }

   /**
    * Definition-level R blockers. Accepted evidence gaps are not included here; the approval
    * service requires an explicit exclusion for each of them.
    */
   public List<String> blockers() {
      return blockers;
   }

   public byte[] canonicalBytes() {
      return canonicalJson(definition).getBytes(StandardCharsets.UTF_8);
   }

   private static Map<String, Object> definitionClarification(ClarificationReport report) {
      Map<String, Object> clarification = report.value();
      Object rawMeta = clarification.get("report_meta");
      if (rawMeta instanceof Map<?, ?> meta) {
         @SuppressWarnings("unchecked")
         Map<String, Object> mutable = (Map<String, Object>) meta;
         mutable.remove("generated_at");
      }
      return clarification;
   }

   /**
    * Manifests are receipts, not immutable copies of the original inputs. Verify their required
    * project-root originals before granting current R/T authority. This does not change digest
    * bytes, promote new evidence, watch execution sidecars, or fetch excluded/unavailable images.
    */
   private static void verifyOriginalReceipts(Workspace workspace,
                                              Map<String, Object> sourceManifest,
                                              Map<String, Object> evidenceManifest) {
      List<Map<String, Object>> documents = maps(sourceManifest.get("documents"),
         SOURCE_PATH + ".documents");
      List<Map<String, Object>> images = maps(evidenceManifest.get("evidence"),
         EVIDENCE_PATH + ".evidence");
      if (documents.size() + (long) images.size() > ArtifactLimits.DEFAULT_MAX_FILES
         || images.size() > ArtifactLimits.DEFAULT_MAX_ATTACHMENTS) {
         throw new IllegalStateException("current original evidence exceeds intake file limits");
      }
      for (Map<String, Object> document : documents) {
         verifyOriginalReceipt(workspace, document, "path",
            ArtifactLimits.DEFAULT_MAX_STAGE_OUTPUT_BYTES);
      }
      for (Map<String, Object> image : images) {
         if (READABLE_STATES.contains(image.get("state"))) {
            verifyOriginalReceipt(workspace, image, "resolvedPath",
               ArtifactLimits.DEFAULT_MAX_IMAGE_BYTES);
         }
      }
   }

   private static void verifyOriginalReceipt(Workspace workspace, Map<String, Object> receipt,
                                              String pathKey, long maximum) {
      String path = requiredString(receipt, pathKey, "original evidence receipt");
      try {
         if (Path.of(path).isAbsolute()) {
            throw new IllegalArgumentException("original receipt path must be project-relative");
         }
         String digest = requiredString(receipt, "sha256", "original evidence receipt");
         Object rawSize = receipt.get("size");
         if (!digest.matches("[0-9a-f]{64}")
            || !(rawSize instanceof Number size)
            || !(rawSize instanceof Byte || rawSize instanceof Short
               || rawSize instanceof Integer || rawSize instanceof Long)
            || size.longValue() < 0 || size.longValue() > maximum) {
            throw new IllegalArgumentException("original receipt requires valid SHA256 and bounded integer size");
         }
         byte[] bytes = ArtifactIO.read(workspace.projectRoot(), Path.of(path), maximum);
         if (bytes.length != size.longValue() || !Sha256.a(bytes).equals(digest)) {
            throw new IllegalArgumentException("original SHA256/size no longer matches its intake receipt");
         }
      } catch (RuntimeException invalid) {
         throw new IllegalStateException("current original evidence is invalid: " + path
            + "; re-intake/review required: " + invalid.getMessage(), invalid);
      }
   }

   private static List<Map<String, Object>> evidenceDisposition(Workspace workspace,
                                                                 Map<String, Object> manifest,
                                                                 List<String> blockers) {
      ImageInspectionLedger ledger = new ImageInspectionLedger(workspace);
      List<Map<String, Object>> rows = maps(manifest.get("evidence"), EVIDENCE_PATH + ".evidence");
      List<Map<String, Object>> dispositions = new ArrayList<>();
      Set<String> seen = new LinkedHashSet<>();
      for (Map<String, Object> row : rows) {
         String evidenceId = requiredString(row, "evidenceId", EVIDENCE_PATH);
         if (!seen.add(evidenceId)) {
            throw new IllegalStateException("evidence manifest contains duplicate evidence id: "
               + evidenceId);
         }
         String state = requiredString(row, "state", EVIDENCE_PATH);
         String sha256 = row.get("sha256") instanceof String text ? text : null;
         String disposition;
         if (GAP_STATES.contains(state)) {
            disposition = "gap";
         } else if (READABLE_STATES.contains(state)) {
            if (sha256 != null && sha256.matches("[0-9a-f]{64}")
               && ledger.inspected(evidenceId, sha256)) {
               disposition = "inspected";
            } else {
               disposition = "unproven";
               blockers.add("image-evidence-unproven:" + evidenceId);
            }
         } else {
            disposition = "invalid";
            blockers.add("image-evidence-invalid:" + evidenceId + ":" + state);
         }
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("evidenceId", evidenceId);
         value.put("state", state);
         value.put("sha256", sha256);
         value.put("disposition", disposition);
         dispositions.add(value);
      }
      dispositions.sort((left, right) -> String.valueOf(left.get("evidenceId"))
         .compareTo(String.valueOf(right.get("evidenceId"))));
      return dispositions;
   }

   private static boolean hasLeafRequirement(List<Map<String, Object>> requirements) {
      for (Map<String, Object> row : requirements) {
         Object parent = row.get("parent");
         Object type = row.get("type");
         Object id = row.get("id");
         if ((parent instanceof String text && !text.isBlank())
            || "req".equals(type)
            || (id instanceof String text && text.startsWith("REQ-"))) {
            return true;
         }
      }
      return false;
   }

   private static void requireManifest(Map<String, Object> manifest, String expectedSchema,
                                       Workspace workspace, String path) {
      if (!expectedSchema.equals(manifest.get("schema"))) {
         throw new IllegalStateException("unsupported manifest schema in " + path + ": "
            + manifest.get("schema"));
      }
      Object flowId = manifest.get("flowId");
      if (!workspace.flowId().equals(flowId)) {
         throw new IllegalStateException(path + " belongs to flow '" + flowId + "', not '"
            + workspace.flowId() + "'");
      }
   }

   private static Map<String, Object> fileArtifact(String path, byte[] bytes) {
      Map<String, Object> artifact = new LinkedHashMap<>();
      artifact.put("path", path);
      artifact.put("sha256", Sha256.a(bytes));
      artifact.put("size", bytes.length);
      return artifact;
   }

   /**
    * JSON definition components are identified by their canonical content, not by incidental
    * whitespace or key ordering in the persisted file.
    */
   private static Map<String, Object> jsonArtifact(String path, Map<String, Object> value) {
      byte[] canonical = canonicalJson(value).getBytes(StandardCharsets.UTF_8);
      Map<String, Object> artifact = new LinkedHashMap<>();
      artifact.put("path", path);
      artifact.put("canonicalSha256", Sha256.a(canonical));
      artifact.put("canonicalSize", canonical.length);
      return artifact;
   }

   /**
    * The clarification artifact is hashed over its canonical definition projection, not over the
    * raw file bytes, so a regenerated {@code generated_at} timestamp cannot invalidate R.
    */
   private static Map<String, Object> canonicalArtifact(String path, byte[] canonicalBytes) {
      Map<String, Object> artifact = new LinkedHashMap<>();
      artifact.put("path", path);
      artifact.put("canonicalSha256", Sha256.a(canonicalBytes));
      artifact.put("canonicalSize", canonicalBytes.length);
      return artifact;
   }

   private static byte[] readRequired(Workspace workspace, String relative) {
      Path path = workspace.resolve(relative);
      if (!Files.isRegularFile(path)) {
         throw new IllegalStateException("R definition artifact is missing: " + path);
      }
      try {
         return Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read R definition artifact: " + path, e);
      }
   }

   private static Map<String, Object> parseObject(byte[] bytes, String path) {
      Object parsed;
      try {
         parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      } catch (RuntimeException e) {
         throw new IllegalStateException("cannot parse " + path + ": " + e.getMessage(), e);
      }
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException(path + " must contain a JSON object");
      }
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }

   private static List<Map<String, Object>> maps(Object value, String path) {
      if (!(value instanceof List<?> list)) {
         throw new IllegalStateException(path + " must be a JSON array");
      }
      List<Map<String, Object>> maps = new ArrayList<>();
      for (Object element : list) {
         if (!(element instanceof Map<?, ?> map)) {
            throw new IllegalStateException(path + " must contain JSON objects");
         }
         Map<String, Object> values = new LinkedHashMap<>();
         map.forEach((key, item) -> values.put(String.valueOf(key), item));
         maps.add(values);
      }
      return maps;
   }

   private static String requiredString(Map<String, Object> map, String key, String path) {
      Object value = map.get(key);
      if (!(value instanceof String text) || text.isBlank()) {
         throw new IllegalStateException(path + " is missing required string field: " + key);
      }
      return text;
   }

   private static String canonicalJson(Object value) {
      StringBuilder out = new StringBuilder();
      canonical(value, out);
      return out.toString();
   }

   private static void canonical(Object value, StringBuilder out) {
      if (value == null) {
         out.append("null");
      } else if (value instanceof String text) {
         out.append('"').append(Json.escape(text)).append('"');
      } else if (value instanceof Boolean || value instanceof Number) {
         out.append(value);
      } else if (value instanceof Map<?, ?> map) {
         out.append('{');
         boolean first = true;
         for (String key : new TreeSet<>(stringKeys(map))) {
            if (!first) {
               out.append(',');
            }
            first = false;
            out.append('"').append(Json.escape(key)).append("\":");
            canonical(map.get(key), out);
         }
         out.append('}');
      } else if (value instanceof List<?> list) {
         out.append('[');
         boolean first = true;
         for (Object element : list) {
            if (!first) {
               out.append(',');
            }
            first = false;
            canonical(element, out);
         }
         out.append(']');
      } else {
         out.append('"').append(Json.escape(String.valueOf(value))).append('"');
      }
   }

   private static Set<String> stringKeys(Map<?, ?> map) {
      Set<String> keys = new LinkedHashSet<>();
      for (Object key : map.keySet()) {
         keys.add(String.valueOf(key));
      }
      return keys;
   }
}
