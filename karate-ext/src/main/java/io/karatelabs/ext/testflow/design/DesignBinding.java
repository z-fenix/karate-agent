package io.karatelabs.ext.testflow.design;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Durable binding between one Design attempt, the exact R approval it consumed and the exact
 * canonical bytes it produced.
 *
 * <p>The binding is the current-attempt pointer. {@code canonicalSha256} covers the full canonical
 * file bytes, while {@code canonicalDefinitionDigest} is the canonical definition projection used
 * by the T gate. Audit, review and export handoffs recheck both the binding and the bytes; a
 * missing, stale, previous-attempt or tampered binding fails closed instead of being consumed.</p>
 */
public record DesignBinding(
   String flowId,
   String attemptId,
   String requirementsApprovalId,
   String requirementsDigest,
   String canonicalSha256,
   String canonicalDefinitionDigest
) {

   public static final String SCHEMA = "karate-test-flow-design-binding/v1";
   public static final String PATH = "design/design-binding.json";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   public DesignBinding {
      requireId("flowId", flowId);
      requireId("attemptId", attemptId);
      requireId("requirementsApprovalId", requirementsApprovalId);
      requireSha("requirementsDigest", requirementsDigest);
      requireSha("canonicalSha256", canonicalSha256);
      requireSha("canonicalDefinitionDigest", canonicalDefinitionDigest);
   }

   /** Builds the binding for exactly the supplied canonical bytes. */
   public static DesignBinding create(Workspace workspace, ApprovalRecord approval,
                                      String attemptId, byte[] canonicalBytes) {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(approval, "approval");
      Objects.requireNonNull(canonicalBytes, "canonicalBytes");
      if (!ApprovalRecord.KIND_REQUIREMENTS.equals(approval.kind())) {
         throw new IllegalArgumentException(
            "a design binding requires a requirements approval, not " + approval.kind());
      }
      JsonNode document;
      try {
         document = MAPPER.readTree(canonicalBytes);
      } catch (RuntimeException e) {
         throw new IllegalArgumentException("canonical cases are not valid JSON", e);
      }
      return new DesignBinding(workspace.flowId(), attemptId, approval.approvalId(),
         approval.digest(), Sha256.a(canonicalBytes),
         CaseRevisionService.definitionDigest(document));
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("schema", SCHEMA);
      value.put("flowId", flowId);
      value.put("attemptId", attemptId);
      value.put("requirementsApprovalId", requirementsApprovalId);
      value.put("requirementsDigest", requirementsDigest);
      value.put("canonicalSha256", canonicalSha256);
      value.put("canonicalDefinitionDigest", canonicalDefinitionDigest);
      return value;
   }

   public static DesignBinding from(Map<String, Object> raw) {
      if (!SCHEMA.equals(raw.get("schema"))) {
         throw new IllegalStateException(
            "unsupported design binding schema: " + raw.get("schema"));
      }
      return new DesignBinding(text(raw, "flowId"), text(raw, "attemptId"),
         text(raw, "requirementsApprovalId"), text(raw, "requirementsDigest"),
         text(raw, "canonicalSha256"), text(raw, "canonicalDefinitionDigest"));
   }

   public ArtifactRef write(Workspace workspace) {
      Objects.requireNonNull(workspace, "workspace");
      byte[] bytes = (Json.of(toMap()).toStringPretty() + "\n")
         .getBytes(StandardCharsets.UTF_8);
      return workspace.replaceAtomic(PATH, bytes);
   }

   public static boolean exists(Workspace workspace) {
      return Files.isRegularFile(workspace.resolve(PATH), LinkOption.NOFOLLOW_LINKS);
   }

   /**
    * Reads the current binding. A missing, symbolic-link or unreadable binding is a fail-closed
    * error, never an empty/default binding.
    */
   public static DesignBinding read(Workspace workspace) {
      Objects.requireNonNull(workspace, "workspace");
      Path path = workspace.resolve(PATH);
      if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw new IllegalStateException(
            "the current design binding is missing or not a regular file: " + path);
      }
      try {
         Object parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalStateException("the design binding must be a JSON object");
         }
         Map<String, Object> values = new LinkedHashMap<>();
         map.forEach((key, value) -> values.put(String.valueOf(key), value));
         return from(values);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the design binding: " + path, e);
      }
   }

   public static void clear(Workspace workspace) {
      Path path = workspace.resolve(PATH);
      try {
         Files.deleteIfExists(path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot clear the current design binding: " + path, e);
      }
   }

   public boolean matches(ApprovalRecord approval) {
      return approval != null
         && ApprovalRecord.KIND_REQUIREMENTS.equals(approval.kind())
         && requirementsApprovalId.equals(approval.approvalId())
         && requirementsDigest.equals(approval.digest());
   }

   private static void requireId(String name, String value) {
      if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
         throw new IllegalArgumentException(name + " is not a valid durable identifier: " + value);
      }
   }

   private static void requireSha(String name, String value) {
      if (value == null || !value.matches("[0-9a-f]{64}")) {
         throw new IllegalArgumentException(
            name + " must be 64 lowercase hexadecimal characters");
      }
   }

   private static String text(Map<String, Object> raw, String key) {
      Object value = raw.get(key);
      if (!(value instanceof String text) || text.isBlank()) {
         throw new IllegalStateException("design binding is missing required field: " + key);
      }
      return text;
   }
}
