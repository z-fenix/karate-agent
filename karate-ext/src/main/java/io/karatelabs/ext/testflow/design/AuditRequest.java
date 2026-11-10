package io.karatelabs.ext.testflow.design;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One read-only audit request.
 *
 * <p>The request never supplies a writable case channel: canonical cases and approved design
 * evidence are values to inspect. When {@link #workspace()} is present the service may write only
 * {@code design/case-audit.json/md}; it must never rewrite the canonical cases, product answers,
 * execution results or bugs. {@link #of(Workspace, boolean)} derives the evidence only from the
 * verified R approval snapshot.</p>
 */
public record AuditRequest(
   String flowId,
   List<CanonicalCase> cases,
   Map<String, Object> analysis,
   String evidenceLevel,
   Map<String, Object> approvedDesignEvidence,
   String requirementsDigest,
   Workspace workspace,
   String auditId
) {

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final String CANONICAL_PATH = "design/canonical-cases.json";
   private static final String DEFAULT_DIGEST = "0".repeat(64);

   public AuditRequest {
      if (flowId == null || !flowId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
         throw new IllegalArgumentException("invalid flowId: " + flowId);
      }
      cases = List.copyOf(Objects.requireNonNull(cases, "cases"));
      analysis = freeze(analysis);
      evidenceLevel = evidenceLevel == null ? "" : evidenceLevel;
      approvedDesignEvidence = freeze(approvedDesignEvidence);
      requirementsDigest = requirementsDigest == null ? DEFAULT_DIGEST : requirementsDigest;
      if (auditId != null && !auditId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
         throw new IllegalArgumentException("invalid auditId: " + auditId);
      }
   }

   public static AuditRequest inMemory(String flowId, List<CanonicalCase> cases,
                                       Map<String, Object> approvedDesignEvidence) {
      String level = approvedDesignEvidence == null ? ""
         : String.valueOf(approvedDesignEvidence.getOrDefault("evidenceLevel", ""));
      return new AuditRequest(flowId, cases, Map.of(), level, approvedDesignEvidence,
         DEFAULT_DIGEST, null, null);
   }

   public static AuditRequest of(Workspace workspace) {
      return of(workspace, false);
   }

   public static AuditRequest of(Workspace workspace, boolean persist) {
      Objects.requireNonNull(workspace, "workspace");
      Map<String, Object> canonical = readObject(workspace.resolve(CANONICAL_PATH));
      List<CanonicalCase> cases = new CanonicalCaseValidator().read(MAPPER.valueToTree(canonical));
      Object level = canonical.get("evidenceLevel");
      ApprovalService approvals = new ApprovalService(workspace.projectRoot());
      ApprovalRecord approval = approvals.requirementsApproval(workspace.flowId());
      if (approval == null) {
         throw new IllegalStateException("audit requires a verified R approval");
      }
      Map<String, Object> evidence = approvedDesignEvidence(workspace, approval);
      return new AuditRequest(workspace.flowId(), cases,
         copyMap(canonical.get("analysis")), level instanceof String text ? text : "", evidence,
         approval.digest(), persist ? workspace : null, null);
   }

   private static Map<String, Object> approvedDesignEvidence(Workspace workspace,
                                                             ApprovalRecord approval) {
      Path path = workspace.resolve(approval.snapshot().path());
      if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw new IllegalStateException("the approval snapshot is missing: " + path);
      }
      Map<String, Object> snapshot;
      try {
         snapshot = parseObject(Files.readAllBytes(path), path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the approval snapshot: " + path, e);
      }
      if (!workspace.flowId().equals(snapshot.get("flowId"))) {
         throw new IllegalStateException("the approval snapshot belongs to another flow");
      }
      Map<String, Object> clarification = map(snapshot.get("clarification"));
      Map<String, Object> understanding = map(clarification.get("requirement_understanding"));
      Map<String, Object> requirements = map(snapshot.get("requirements"));
      Map<String, Object> requirementsSnapshot = map(requirements.get("snapshot"));
      Object fromClarification = understanding.get("design_evidence");
      Object fromSnapshot = requirementsSnapshot.get("designEvidence");
      if (!(fromClarification instanceof Map<?, ?>)
         || !(fromSnapshot instanceof Map<?, ?>)) {
         throw new IllegalStateException(
            "the verified R approval has no structured design evidence; audit cannot run");
      }
      if (!fromClarification.equals(fromSnapshot)) {
         throw new IllegalStateException(
            "the approved clarification and requirements-snapshot design evidence disagree");
      }
      return copyMap(fromClarification);
   }

   private static Map<String, Object> freeze(Map<String, Object> value) {
      return copyMap(value);
   }

   private static Map<String, Object> copyMap(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return Map.of();
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), deep(item)));
      return Map.copyOf(copy);
   }

   private static Object deep(Object value) {
      if (value instanceof Map<?, ?> map) {
         Map<String, Object> copy = new LinkedHashMap<>();
         map.forEach((key, item) -> copy.put(String.valueOf(key), deep(item)));
         return Map.copyOf(copy);
      }
      if (value instanceof List<?> list) {
         List<Object> copy = new ArrayList<>();
         for (Object item : list) {
            copy.add(deep(item));
         }
         return List.copyOf(copy);
      }
      return value;
   }

   private static Map<String, Object> parseObject(byte[] bytes, Path path) {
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

   private static Map<String, Object> readObject(Path path) {
      if (!Files.isRegularFile(path)) {
         throw new IllegalStateException("canonical cases are missing: " + path);
      }
      try {
         return parseObject(Files.readAllBytes(path), path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read canonical cases: " + path, e);
      }
   }

   private static Map<String, Object> map(Object value) {
      if (!(value instanceof Map<?, ?> raw)) {
         return Map.of();
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      raw.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }
}
