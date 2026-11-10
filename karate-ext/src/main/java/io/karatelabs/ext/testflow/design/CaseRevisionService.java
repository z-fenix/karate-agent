package io.karatelabs.ext.testflow.design;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.TestFlowStateMachine;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Externally authorized case revision, confined to {@code CASE_REVISING}.
 *
 * <p>The revision service applies an explicit old-to-new mapping, excludes the replaced IDs from
 * the current set, retains source links, records actor/origin/previous-and-new digests in
 * {@code design/case-revisions.json}, reruns the read-only audit and returns to {@code AUDITING}.
 * A replacement never inherits a previous T approval: the next T digest must be reviewed and
 * approved again.</p>
 */
public final class CaseRevisionService {

   public static final String REVISIONS_SCHEMA = "karate-test-flow-case-revisions/v1";

   private static final String CANONICAL_PATH = "design/canonical-cases.json";
   private static final Pattern ORIGIN = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{1,31}");
   private static final Set<String> INTERNAL = Set.of(
      "stage", "model", "llm", "agent", "system", "document", "flow");
   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final TestFlowStateMachine STATE_MACHINE = new TestFlowStateMachine();

   public RevisionResult revise(RevisionRequest request) throws ApprovalRequiredException {
      Objects.requireNonNull(request, "request");
      validateAuthority(request);
      Workspace workspace = request.workspace();
      if (workspace == null) {
         throw new IllegalArgumentException("revision requires an explicit flow workspace");
      }
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> reviseLocked(workspace, store, request));
      } catch (ApprovalRequiredException | IllegalArgumentException e) {
         throw e;
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("case revision failed", e);
      }
   }

   public static String definitionDigest(Workspace workspace) {
      Objects.requireNonNull(workspace, "workspace");
      Path path = workspace.resolve(CANONICAL_PATH);
      if (!Files.isRegularFile(path)) {
         throw new IllegalStateException("canonical cases are missing: " + path);
      }
      try {
         return definitionDigest(MAPPER.readTree(Files.readAllBytes(path)));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read canonical cases: " + path, e);
      }
   }

   /**
    * Canonical definition projection. Execution results and the independent automation execution
    * projection (status/script/evidence) are deliberately excluded so normal execution write-back
    * cannot invalidate an approved T definition.
    */
   public static String definitionDigest(JsonNode document) {
      Map<String, Object> definition = definition(document);
      return Sha256.a(canonicalJson(definition));
   }

   private RevisionResult reviseLocked(Workspace workspace, FlowStore store,
                                       RevisionRequest request)
      throws ApprovalRequiredException {
      TestFlowSnapshot flow = store.load();
      if (flow.mode() == TestFlowMode.ANALYSIS || flow.state().isTerminal()) {
         throw new ApprovalRequiredException(
            "a " + flow.mode().name() + "/" + flow.state().name()
               + " flow cannot be revised");
      }
      if (flow.state() != TestFlowState.CASE_REVISING
         && flow.state() != TestFlowState.AUDITING
         && flow.state() != TestFlowState.AWAITING_CASE_REVIEW) {
         throw new ApprovalRequiredException(
            "revision is only available before case approval, not " + flow.state().name());
      }
      // Validate the entire revision before changing any state or artifact.
      JsonNode currentDocument = readDocument(workspace);
      String previousDigest = definitionDigest(currentDocument);
      if (request.expectedDigest() == null || request.expectedDigest().isBlank()) {
         throw new ApprovalRequiredException(
            "an explicit expected digest is required to authorize case revision");
      }
      if (!request.expectedDigest().equals(previousDigest)) {
         throw new ApprovalRequiredException(
            "stale canonical case digest: the cases changed after the reviewer saw them");
      }

      List<CanonicalCase> current = new CanonicalCaseValidator().read(currentDocument);
      Map<String, CanonicalCase> byId = new LinkedHashMap<>();
      for (CanonicalCase value : current) {
         byId.put(value.caseId(), value);
      }
      Map<String, RevisionRequest.CaseRevision> replacements = new LinkedHashMap<>();
      Set<String> newIds = new LinkedHashSet<>();
      for (RevisionRequest.CaseRevision revision : request.revisions()) {
         CanonicalCase original = byId.get(revision.oldCaseId());
         if (original == null) {
            throw new IllegalArgumentException(
               "revision references an unknown case: " + revision.oldCaseId());
         }
         if (!revision.newCaseId().equals(revision.replacement().caseId())) {
            throw new IllegalArgumentException(
               "revision newCaseId does not match the replacement caseId: "
                  + revision.newCaseId());
         }
         if (byId.containsKey(revision.newCaseId())
            && !revision.newCaseId().equals(revision.oldCaseId())) {
            throw new IllegalArgumentException(
               "revision would duplicate an existing case ID: " + revision.newCaseId());
         }
         if (!newIds.add(revision.newCaseId())) {
            throw new IllegalArgumentException(
               "two revisions produce the same case ID: " + revision.newCaseId());
         }
         if (replacements.put(revision.oldCaseId(), revision) != null) {
            throw new IllegalArgumentException(
               "case is revised more than once: " + revision.oldCaseId());
         }
         retainSourceLinks(original, revision.replacement());
      }

      List<CanonicalCase> next = new ArrayList<>();
      for (CanonicalCase value : current) {
         RevisionRequest.CaseRevision revision = replacements.get(value.caseId());
         next.add(revision == null ? value : revision.replacement());
      }
      ObjectNode document = toDocument(currentDocument, next);
      List<io.karatelabs.ext.testflow.core.ValidationIssue> issues =
         new CanonicalCaseValidator().validate(document);
      if (!issues.isEmpty()) {
         throw new IllegalArgumentException(
            "revised canonical cases violate the contract: " + issues);
      }
      String canonicalDigest = definitionDigest(document);
      byte[] canonicalBytes = (MAPPER.writeValueAsString(document) + "\n")
         .getBytes(StandardCharsets.UTF_8);

      String revisionId = "revision-" + UUID.randomUUID();
      String revisedAt = Instant.now().toString();
      List<RevisionResult.Mapping> mappings = new ArrayList<>();
      List<Map<String, Object>> mappingRows = new ArrayList<>();
      for (RevisionRequest.CaseRevision revision : request.revisions()) {
         mappings.add(new RevisionResult.Mapping(revision.oldCaseId(), revision.newCaseId(),
            revision.changeReason()));
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("oldCaseId", revision.oldCaseId());
         row.put("newCaseId", revision.newCaseId());
         row.put("changeReason", revision.changeReason());
         mappingRows.add(row);
      }

      // Everything above is validation only. The remaining writes are transactional under the
      // existing re-entrant flow lock: on any failure, canonical cases, revision history, audit
      // artifacts, flow state and the T pointer are restored to their pre-revision values.
      RestorePoint restore = RestorePoint.capture(workspace, store.load());
      try {
         if (flow.state() != TestFlowState.CASE_REVISING) {
            store.update(currentFlow -> STATE_MACHINE.transition(currentFlow,
               TestFlowState.CASE_REVISING));
         }
         workspace.replaceAtomic(CANONICAL_PATH, canonicalBytes);
         appendRevision(workspace, request, revisionId, revisedAt, previousDigest,
            canonicalDigest, mappingRows);
         invalidateT(store);

         CaseAudit audit = new CaseAuditService().audit(AuditRequest.of(workspace, true));
         DesignBinding binding = revisedBinding(workspace, canonicalBytes, revisionId);
         binding.write(workspace);
         TestFlowState target = CaseAudit.INSUFFICIENT.equals(audit.admission())
            ? TestFlowState.CLARIFYING : TestFlowState.AUDITING;
         store.update(snapshot -> {
            TestFlowSnapshot advanced = STATE_MACHINE.transition(snapshot, target);
            Map<String, Object> data = new LinkedHashMap<>(advanced.data());
            data.put("designBinding", binding.toMap());
            data.remove("designExport");
            data.remove("designAudit");
            return advanced.withData(data);
         });
         DesignAttemptArchive.archive(workspace, store,
            DesignAttemptArchive.Scope.REPORTS_ONLY);
         return new RevisionResult(revisionId, workspace.flowId(), previousDigest,
            canonicalDigest, audit.digest(), mappings, audit, target);
      } catch (RuntimeException | Error e) {
         restore.rollback(workspace, store, e);
         throw e;
      }
   }

   private DesignBinding revisedBinding(Workspace workspace, byte[] canonicalBytes,
                                        String revisionId) throws ApprovalRequiredException {
      ApprovalService approvals = new ApprovalService(workspace.projectRoot());
      ApprovalRecord approval = approvals.requirementsApproval(workspace.flowId());
      if (approval == null || !approvals.isCurrent(approval)) {
         throw new ApprovalRequiredException(
            "an authorized revision requires a current R approval");
      }
      String attemptId;
      try {
         attemptId = DesignBinding.read(workspace).attemptId();
      } catch (RuntimeException e) {
         attemptId = "design-" + revisionId;
      }
      return DesignBinding.create(workspace, approval, attemptId, canonicalBytes);
   }

   record RestorePoint(TestFlowSnapshot flow, byte[] canonical, byte[] auditJson,
                       byte[] auditMd, byte[] revisions, byte[] binding) {

      static RestorePoint capture(Workspace workspace, TestFlowSnapshot flow) {
         return new RestorePoint(flow,
            readBytes(workspace, "design/canonical-cases.json"),
            readBytes(workspace, "design/case-audit.json"),
            readBytes(workspace, "design/case-audit.md"),
            readBytes(workspace, "design/case-revisions.json"),
            readBytes(workspace, DesignBinding.PATH));
      }

      /**
       * Attempts every restore even when one fails; the original revision exception is always
       * preserved and secondary rollback failures are attached as suppressed.
       */
      void rollback(Workspace workspace, FlowStore store, Throwable original) {
         restore(workspace, "design/canonical-cases.json", canonical, original);
         restore(workspace, "design/case-audit.json", auditJson, original);
         restore(workspace, "design/case-audit.md", auditMd, original);
         restore(workspace, "design/case-revisions.json", revisions, original);
         restore(workspace, DesignBinding.PATH, binding, original);
         try {
            store.update(current -> current.withState(flow.state()).withData(flow.data()));
         } catch (Throwable rollbackFailure) {
            original.addSuppressed(rollbackFailure);
         }
      }

      private static byte[] readBytes(Workspace workspace, String relative) {
         Path path = workspace.resolve(relative);
         if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            return null;
         }
         try {
            return Files.readAllBytes(path);
         } catch (IOException e) {
            throw new UncheckedIOException("cannot snapshot revision artifact: " + path, e);
         }
      }

      private static void restore(Workspace workspace, String relative, byte[] bytes,
                                  Throwable original) {
         try {
            Path path = workspace.resolve(relative);
            if (bytes != null) {
               workspace.replaceAtomic(relative, bytes);
               return;
            }
            if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
               && !Files.isSymbolicLink(path)) {
               Files.delete(path);
            }
         } catch (Throwable rollbackFailure) {
            original.addSuppressed(rollbackFailure);
         }
      }
   }

   private void retainSourceLinks(CanonicalCase original, CanonicalCase replacement)
      throws ApprovalRequiredException {
      List<String> originalCitations = citations(original);
      if (originalCitations.isEmpty()) {
         return;
      }
      Set<String> replacementCitations = new LinkedHashSet<>(citations(replacement));
      for (String citation : originalCitations) {
         if (!replacementCitations.contains(citation)) {
            throw new ApprovalRequiredException(
               "revision must retain the original source links for " + original.caseId());
         }
      }
   }

   private List<String> citations(CanonicalCase value) {
      Object raw = value.metadata().get("sourceCitations");
      if (!(raw instanceof List<?> list)) {
         return List.of();
      }
      List<String> result = new ArrayList<>();
      for (Object element : list) {
         result.add(canonicalJson(element));
      }
      return result;
   }

   private void invalidateT(FlowStore store) {
      TestFlowSnapshot current = store.load();
      Object existing = current.data().get("casesApproval");
      if (existing == null) {
         return;
      }
      store.update(snapshot -> {
         Map<String, Object> data = new LinkedHashMap<>(snapshot.data());
         data.remove("casesApproval");
         Map<String, Object> marker = new LinkedHashMap<>();
         marker.put("reason", "authorized-revision");
         data.put("casesApprovalInvalidated", marker);
         return snapshot.withData(data);
      });
   }

   private void appendRevision(Workspace workspace, RevisionRequest request, String revisionId,
                               String revisedAt, String previousDigest, String canonicalDigest,
                               List<Map<String, Object>> mappings) {
      Path path = workspace.resolve("design/case-revisions.json");
      List<Map<String, Object>> history = new ArrayList<>();
      Set<String> knownRevisionIds = new LinkedHashSet<>();
      if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         try {
            Object parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
            if (parsed instanceof Map<?, ?> map) {
               if (map.get("history") instanceof List<?> list) {
                  for (Object element : list) {
                     if (element instanceof Map<?, ?> row) {
                        Map<String, Object> copy = copyMap(row);
                        history.add(copy);
                        if (copy.get("revisionId") instanceof String id) {
                           knownRevisionIds.add(id);
                        }
                     }
                  }
               }
               Map<String, Object> previous = copyMap(map);
               if (previous.get("revisionId") instanceof String id
                  && knownRevisionIds.add(id)) {
                  history.add(previous);
               }
            }
         } catch (IOException e) {
            throw new UncheckedIOException("cannot read case revisions: " + path, e);
         }
      }
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("schema", REVISIONS_SCHEMA);
      value.put("flowId", workspace.flowId());
      value.put("revisionId", revisionId);
      value.put("actor", request.actor());
      value.put("origin", request.origin());
      value.put("revisedAt", revisedAt);
      value.put("reason", request.reason());
      value.put("comments", request.comments());
      value.put("previousDigest", previousDigest);
      value.put("canonicalDigest", canonicalDigest);
      value.put("mappings", mappings);
      value.put("history", history);
      workspace.replaceAtomic("design/case-revisions.json",
         (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8));
   }

   private JsonNode readDocument(Workspace workspace) {
      Path path = workspace.resolve(CANONICAL_PATH);
      if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw new IllegalStateException("canonical cases are missing: " + path);
      }
      try {
         return MAPPER.readTree(Files.readAllBytes(path));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read canonical cases: " + path, e);
      }
   }

   private ObjectNode toDocument(JsonNode current, List<CanonicalCase> cases) {
      ObjectNode document = MAPPER.createObjectNode();
      document.put("schema", CanonicalCaseValidator.SCHEMA);
      JsonNode level = current.get("evidenceLevel");
      if (level != null && level.isTextual()) {
         document.put("evidenceLevel", level.asText());
      }
      if (current.has("analysis")) {
         document.set("analysis", current.get("analysis"));
      }
      ArrayNode array = document.putArray("cases");
      for (CanonicalCase value : cases) {
         ObjectNode node = array.addObject();
         node.put("caseId", value.caseId());
         node.put("module", value.module());
         node.put("title", value.title());
         node.put("preconditions", value.preconditions());
         node.put("steps", value.steps());
         node.put("expectedResult", value.expectedResult());
         node.put("priority", value.priority());
         node.put("executionResult", value.executionResult());
         node.put("caseSet", value.caseSet());
         if (value.gap() != null) {
            node.put("gap", value.gap());
         }
         node.set("metadata", MAPPER.valueToTree(value.metadata()));
      }
      return document;
   }

   private static Map<String, Object> definition(JsonNode document) {
      Map<String, Object> definition = new LinkedHashMap<>();
      definition.put("schema", text(document.get("schema")));
      definition.put("evidenceLevel", text(document.get("evidenceLevel")));
      List<Map<String, Object>> cases = new ArrayList<>();
      JsonNode array = document.get("cases");
      if (array != null && array.isArray()) {
         for (int index = 0; index < array.size(); index++) {
            cases.add(definitionCase(array.get(index)));
         }
      }
      cases.sort((left, right) -> String.valueOf(left.get("caseId"))
         .compareTo(String.valueOf(right.get("caseId"))));
      definition.put("cases", cases);
      return definition;
   }

   private static Map<String, Object> definitionCase(JsonNode value) {
      Map<String, Object> definition = new LinkedHashMap<>();
      for (String field : List.of("caseId", "module", "title", "preconditions", "steps",
         "expectedResult", "priority", "caseSet", "gap")) {
         JsonNode node = value.get(field);
         if (node != null && !node.isNull()) {
            definition.put(field, node.isTextual() ? node.asText() : node.toString());
         }
      }
      Map<String, Object> metadata = new LinkedHashMap<>();
      JsonNode metadataNode = value.get("metadata");
      if (metadataNode != null && metadataNode.isObject()) {
         for (String key : metadataNode.propertyNames()) {
            metadata.put(key, projectMetadata(metadataNode.get(key)));
         }
      }
      Map<String, Object> automation = new LinkedHashMap<>();
      Object rawAutomation = metadata.get("automation");
      if (rawAutomation instanceof Map<?, ?> map) {
         Object candidate = map.get("candidate");
         Object layer = map.get("layer");
         Object reason = map.get("reason");
         if (candidate != null) {
            automation.put("candidate", candidate);
         }
         if (layer != null) {
            automation.put("layer", layer);
         }
         if (reason != null) {
            automation.put("reason", reason);
         }
         metadata.put("automation", automation);
      }
      definition.put("metadata", metadata);
      return definition;
   }

   private static Object projectMetadata(JsonNode node) {
      if (node == null || node.isNull()) {
         return null;
      }
      if (node.isObject()) {
         Map<String, Object> map = new LinkedHashMap<>();
         for (String field : node.propertyNames()) {
            map.put(field, projectMetadata(node.get(field)));
         }
         return map;
      }
      if (node.isArray()) {
         List<Object> list = new ArrayList<>();
         for (int index = 0; index < node.size(); index++) {
            list.add(projectMetadata(node.get(index)));
         }
         return list;
      }
      if (node.isBoolean()) {
         return node.asBoolean();
      }
      if (node.isNumber()) {
         return node.numberValue();
      }
      return node.asText();
   }

   private static String text(JsonNode node) {
      return node == null || node.isNull() ? "" : node.asText();
   }

   private static Map<String, Object> copyMap(Map<?, ?> map) {
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, value) -> copy.put(String.valueOf(key), value));
      return copy;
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

   private static void validateAuthority(RevisionRequest request)
      throws ApprovalRequiredException {
      String actor = request.actor();
      if (actor == null || actor.isBlank()) {
         throw new ApprovalRequiredException("an external revision actor is required");
      }
      if (INTERNAL.contains(actor.trim().toLowerCase(Locale.ROOT))) {
         throw new ApprovalRequiredException(
            "stage/model text cannot authorize case revision: " + actor);
      }
      String origin = request.origin();
      if (origin == null || !ORIGIN.matcher(origin).matches()
         || INTERNAL.contains(origin.toLowerCase(Locale.ROOT))) {
         throw new ApprovalRequiredException("an external revision origin is required");
      }
   }
}
