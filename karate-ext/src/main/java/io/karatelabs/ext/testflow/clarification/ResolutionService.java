package io.karatelabs.ext.testflow.clarification;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Applies explicit clarification resolutions and (when a workspace is supplied) persists the
 * canonical report, the four-part Markdown view and the append-only resolution log.
 *
 * <p>An answer is not a confirmation. A P0 closes only when a raw product answer, a
 * {@code confirmed} resolution and a non-empty basis/actor are all present. The service never
 * reads document or model text to decide a resolution, and it never creates an approval: Task 5
 * owns gate R and the trusted-actor policy.</p>
 */
public final class ResolutionService {

   /**
    * Audit actor recorded for raw answers imported from a workbook. This is provenance only: it is
    * never a confirmation actor and cannot close a P0.
    */
   public static final String XLSX_IMPORT_ACTOR = "xlsx-import";

   private final Workspace workspace;
   private ClarificationReport report;

   public ResolutionService(ClarificationReport report) {
      this(null, report);
   }

   public ResolutionService(Workspace workspace, ClarificationReport report) {
      this.workspace = workspace;
      this.report = Objects.requireNonNull(report, "report");
   }

   public ClarificationReport report() {
      return report;
   }

   public ClarificationReport resolve(ResolutionRequest request) {
      return resolve(List.of(request));
   }

   public ClarificationReport resolve(List<ResolutionRequest> requests) {
      Objects.requireNonNull(requests, "requests");
      if (requests.isEmpty()) {
         return report;
      }
      Map<String, Object> value = report.value();
      List<Map<String, Object>> logLines = new ArrayList<>();
      ClarificationReport nextReport = report;
      for (ResolutionRequest request : requests) {
         String resolvedId = apply(value, request);
         nextReport = ClarificationReport.from(value);
         logLines.add(logLine(request, resolvedId, nextReport.digest()));
         value = nextReport.value();
      }
      persist(nextReport, logLines);
      report = nextReport;
      return report;
   }

   /**
    * Import raw product answers read from a filled workbook.
    *
    * <p>Every imported value is recorded as {@code answered} with the import actor as provenance.
    * It can never confirm a question, because the workbook has no trusted basis/confirmation actor
    * and a P0 closes only through the explicit control-surface confirmation path. Unknown,
    * duplicate or already-confirmed-and-different answers fail closed, and a failed batch does not
    * advance the in-memory report.</p>
    */
   public ClarificationReport importAnswers(ResolutionBatch batch) {
      Objects.requireNonNull(batch, "batch");
      if (batch.isEmpty()) {
         return report;
      }
      Map<String, Object> value = report.value();
      List<Map<String, Object>> logLines = new ArrayList<>();
      ClarificationReport nextReport = report;
      for (ResolutionBatch.Answer answer : batch.answers()) {
         List<Map<String, Object>> questions = questions(value);
         Map<String, Object> question = find(questions, answer.questionId());
         if (question == null) {
            throw new IllegalArgumentException(
               "unknown question id: " + answer.questionId());
         }
         if (!importAnswer(question, answer)) {
            continue;
         }
         recomputeAdmission(value);
         nextReport = ClarificationReport.from(value);
         logLines.add(importLogLine(answer, nextReport.digest()));
         value = nextReport.value();
      }
      if (!logLines.isEmpty()) {
         persist(nextReport, logLines);
      }
      report = nextReport;
      return report;
   }

   /**
    * Applies one imported answer. A blank workbook answer is not input. A raw answer that is
    * already recorded is immutable: a different value requires an explicit follow-up question.
    */
   private boolean importAnswer(Map<String, Object> question,
                                ResolutionBatch.Answer answer) {
      String incoming = answer.productAnswer();
      if (incoming.isBlank()) {
         if (nonBlank(answer.note())) {
            throw new IllegalArgumentException(
               "a note without a product answer is not an answer; provide the raw product answer");
         }
         return false;
      }
      Map<String, Object> resolution = resolution(question);
      String status = string(resolution.get("status"));
      String existing = string(question.get("product_answer"));
      if (nonBlank(existing) && !existing.equals(incoming)) {
         throw new IllegalArgumentException(
            "raw product answer must be preserved; use a follow-up question instead of rewriting it");
      }
      boolean changed = false;
      if (!incoming.equals(existing)) {
         question.put("product_answer", incoming);
         changed = true;
      }
      if (nonBlank(answer.note()) && !answer.note().equals(string(question.get("note")))) {
         question.put("note", answer.note());
         changed = true;
      }
      if (!"confirmed".equals(status)) {
         if (!"answered".equals(status)) {
            resolution.put("status", "answered");
            changed = true;
         }
         if (!nonBlank(string(resolution.get("actor")))) {
            resolution.put("actor", XLSX_IMPORT_ACTOR);
            changed = true;
         }
         question.put("resolution", resolution);
         question.put("blocking_status",
            blockingFor(string(question.get("priority")), false));
      }
      return changed;
   }

   private static Map<String, Object> importLogLine(ResolutionBatch.Answer answer,
                                                    String digest) {
      Map<String, Object> line = new LinkedHashMap<>();
      line.put("action", "answer");
      line.put("question_id", answer.questionId());
      line.put("product_answer", answer.productAnswer());
      if (nonBlank(answer.note())) {
         line.put("note", answer.note());
      }
      line.put("actor", XLSX_IMPORT_ACTOR);
      line.put("source", "xlsx");
      line.put("report_digest", digest);
      return line;
   }

   private String apply(Map<String, Object> value, ResolutionRequest request) {
      List<Map<String, Object>> questions = questions(value);
      String resolvedId;
      if (request.action() == ResolutionRequest.Action.FOLLOW_UP) {
         Map<String, Object> followUp = followUpQuestion(questions.size() + 1, request);
         resolvedId = string(followUp.get("id"));
         questions.add(followUp);
      } else {
         Map<String, Object> question = find(questions, request.questionId());
         if (question == null) {
            throw new IllegalArgumentException("unknown question id: " + request.questionId());
         }
         if (request.action() == ResolutionRequest.Action.ANSWER) {
            answer(question, request);
         } else {
            confirm(question, request);
         }
         resolvedId = request.questionId();
      }
      value.put("questions", questions);
      recomputeAdmission(value);
      return resolvedId;
   }

   private void answer(Map<String, Object> question, ResolutionRequest request) {
      Map<String, Object> resolution = resolution(question);
      if ("confirmed".equals(string(resolution.get("status")))) {
         throw new IllegalArgumentException(
            "a confirmed question cannot be downgraded to answered; open a follow-up question instead");
      }
      String existing = string(question.get("product_answer"));
      String raw = request.productAnswer();
      if (nonBlank(existing) && !existing.equals(raw)) {
         throw new IllegalArgumentException(
            "raw product answer must be preserved; use a follow-up question instead of rewriting it");
      }
      question.put("product_answer", raw);
      resolution.put("status", "answered");
      if (nonBlank(request.actor())) {
         resolution.put("actor", request.actor());
      }
      question.put("resolution", resolution);
      question.put("blocking_status", blockingFor(string(question.get("priority")), false));
   }

   private void confirm(Map<String, Object> question, ResolutionRequest request) {
      Map<String, Object> resolution = resolution(question);
      String existingAnswer = string(question.get("product_answer"));
      String requestedAnswer = request.productAnswer();
      String raw;
      if (nonBlank(requestedAnswer)) {
         if (nonBlank(existingAnswer) && !existingAnswer.equals(requestedAnswer)) {
            throw new IllegalArgumentException(
               "raw product answer must be preserved; confirmation cannot rewrite it");
         }
         raw = requestedAnswer;
      } else {
         raw = existingAnswer;
      }
      if (!nonBlank(raw)) {
         throw new IllegalArgumentException("cannot confirm without a non-empty product_answer");
      }

      String existingBasis = string(resolution.get("basis"));
      if (nonBlank(existingBasis) && !existingBasis.equals(request.basis())) {
         throw new IllegalArgumentException(
            "confirmation basis must be preserved; it cannot be rewritten");
      }
      String existingActor = string(resolution.get("actor"));
      if ("confirmed".equals(string(resolution.get("status")))
         && nonBlank(existingActor) && !existingActor.equals(request.actor())) {
         throw new IllegalArgumentException(
            "the actor recorded on a confirmed question must be preserved");
      }

      question.put("product_answer", raw);
      Map<String, Object> confirmed = new LinkedHashMap<>();
      confirmed.put("status", "confirmed");
      confirmed.put("basis", request.basis());
      confirmed.put("actor", request.actor());
      question.put("resolution", confirmed);
      question.put("blocking_status", ClarificationValidator.NON_BLOCKING);
   }

   private Map<String, Object> followUpQuestion(int number, ResolutionRequest request) {
      Map<String, Object> question = new LinkedHashMap<>();
      question.put("id", String.format(Locale.ROOT, "Q%03d", number));
      question.put("category", request.category());
      question.put("question", request.question());
      question.put("impact_scope", request.impactScope());
      question.put("priority", request.priority());
      question.put("blocking_status", blockingFor(request.priority(), false));
      question.put("product_answer", "");
      question.put("note", "");
      Map<String, Object> resolution = new LinkedHashMap<>();
      resolution.put("status", "open");
      question.put("resolution", resolution);
      return question;
   }

   private void recomputeAdmission(Map<String, Object> value) {
      List<Map<String, Object>> questions = questions(value);
      boolean p0Blocking = false;
      boolean hasP1OrP2 = false;
      for (Map<String, Object> question : questions) {
         String priority = string(question.get("priority"));
         if ("P0".equals(priority)) {
            if (!closed(question)) {
               p0Blocking = true;
            }
         } else if ("P1".equals(priority) || "P2".equals(priority)) {
            hasP1OrP2 = true;
         }
      }

      Map<String, Object> admission = map(value.get("admission"));
      String result = string(admission.get("result"));
      if (p0Blocking) {
         if (!"不建议开测".equals(result) && !"不可开测".equals(result)) {
            admission.put("result", "不建议开测");
            result = "不建议开测";
         }
      } else if ("不建议开测".equals(result)) {
         result = hasP1OrP2 ? "有条件开测" : "可开测";
         admission.put("result", result);
      }
      boolean canGenerate = !p0Blocking
         && ("可开测".equals(result) || "有条件开测".equals(result));
      admission.put("has_p0_blocking", p0Blocking);
      admission.put("can_generate_test_cases", canGenerate);
      admission.put("largest_risk", largestRisk(p0Blocking, result, questions));
   }

   /**
    * Keeps the persisted JSON and the four-part Markdown consistent: the risk line is recomputed
    * from the questions that are still unresolved under the same answer+confirmed+basis+actor
    * definition used for P0 closure.
    */
   private static String largestRisk(boolean p0Blocking, String result,
                                     List<Map<String, Object>> questions) {
      if (p0Blocking) {
         return withQuestion("P0 未确认", firstUnresolved(questions, "P0"));
      }
      String p1 = firstUnresolved(questions, "P1");
      if (!p1.isEmpty()) {
         return withQuestion("P1 风险未确认", p1);
      }
      String p2 = firstUnresolved(questions, "P2");
      if (!p2.isEmpty()) {
         return withQuestion("P2 细节待确认", p2);
      }
      return "不可开测".equals(result) ? "需求目标或流程仍需重新确认" : "无未解决风险";
   }

   private static String withQuestion(String prefix, String question) {
      return question.isEmpty() ? prefix : prefix + "：" + question;
   }

   private static String firstUnresolved(List<Map<String, Object>> questions, String priority) {
      for (Map<String, Object> question : questions) {
         if (priority.equals(string(question.get("priority"))) && !closed(question)) {
            String text = string(question.get("question"));
            return text == null ? "" : text;
         }
      }
      return "";
   }

   private static boolean closed(Map<String, Object> question) {
      Map<String, Object> resolution = resolution(question);
      return "confirmed".equals(string(resolution.get("status")))
         && nonBlank(string(question.get("product_answer")))
         && nonBlank(string(resolution.get("basis")))
         && nonBlank(string(resolution.get("actor")));
   }

   /**
    * Publishes the candidate report and its audit line as one rollback-safe unit.
    *
    * <p>The candidate is serialized before any write, while the previous JSON, Markdown and log
    * artifacts are snapshotted first. Any failure restores the exact prior artifact state (content
    * and file/directory type) and rethrows the original exception. Rollback failures are attached as
    * suppressed exceptions, never replacing the original failure. The in-memory report is only
    * assigned by the caller after this method returns.</p>
    */
   private void persist(ClarificationReport candidate, List<Map<String, Object>> logLines) {
      if (workspace == null) {
         return;
      }
      String jsonPath = "clarification/clarification-report.json";
      String markdownPath = "clarification/clarification-report.md";
      String logPath = "clarification/resolutions.jsonl";
      Map<String, ArtifactSnapshot> snapshots = new LinkedHashMap<>();
      snapshots.put(jsonPath, ArtifactSnapshot.capture(workspace.resolve(jsonPath)));
      snapshots.put(markdownPath, ArtifactSnapshot.capture(workspace.resolve(markdownPath)));
      snapshots.put(logPath, ArtifactSnapshot.capture(workspace.resolve(logPath)));

      try {
         byte[] json = (Json.of(candidate.value()).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8);
         workspace.replaceAtomic(jsonPath, json);
         workspace.replaceAtomic(markdownPath,
            candidate.markdown().getBytes(StandardCharsets.UTF_8));

         StringBuilder log = new StringBuilder();
         Path existing = workspace.resolve(logPath);
         if (Files.isRegularFile(existing)) {
            try {
               log.append(Files.readString(existing, StandardCharsets.UTF_8));
            } catch (java.io.IOException e) {
               throw new java.io.UncheckedIOException(
                  "cannot read resolution log: " + existing, e);
            }
         }
         for (Map<String, Object> line : logLines) {
            log.append(Json.of(line).toString()).append('\n');
         }
         workspace.replaceAtomic(logPath, log.toString().getBytes(StandardCharsets.UTF_8));
      } catch (RuntimeException | Error failure) {
         for (ArtifactSnapshot snapshot : snapshots.values()) {
            try {
               snapshot.restore();
            } catch (Throwable rollbackFailure) {
               failure.addSuppressed(rollbackFailure);
            }
         }
         throw failure;
      }
   }

   /** Exact prior state of one durable artifact; directories are restored as directories. */
   private record ArtifactSnapshot(Path path, boolean existed, boolean directory, byte[] bytes) {

      static ArtifactSnapshot capture(Path path) {
         boolean existed = Files.exists(path);
         boolean directory = Files.isDirectory(path);
         byte[] bytes = null;
         if (existed && !directory) {
            try {
               bytes = Files.readAllBytes(path);
            } catch (java.io.IOException e) {
               throw new java.io.UncheckedIOException(
                  "cannot snapshot artifact: " + path, e);
            }
         }
         return new ArtifactSnapshot(path, existed, directory, bytes);
      }

      void restore() throws java.io.IOException {
         if (directory) {
            if (!Files.isDirectory(path)) {
               Files.deleteIfExists(path);
               Files.createDirectories(path);
            }
            return;
         }
         if (!existed) {
            Files.deleteIfExists(path);
            return;
         }
         if (Files.isDirectory(path)) {
            Files.deleteIfExists(path);
         }
         Path parent = path.getParent();
         if (parent != null) {
            Files.createDirectories(parent);
         }
         Files.write(path, bytes, java.nio.file.StandardOpenOption.CREATE,
            java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
            java.nio.file.StandardOpenOption.WRITE);
      }
   }

   private static Map<String, Object> logLine(ResolutionRequest request, String resolvedQuestionId,
                                               String digest) {
      Map<String, Object> line = new LinkedHashMap<>();
      line.put("action", request.action().name().toLowerCase(Locale.ROOT));
      if (resolvedQuestionId != null) {
         line.put("question_id", resolvedQuestionId);
      }
      if (request.productAnswer() != null) {
         line.put("product_answer", request.productAnswer());
      }
      if (request.basis() != null) {
         line.put("basis", request.basis());
      }
      line.put("actor", request.actor());
      if (request.action() == ResolutionRequest.Action.FOLLOW_UP) {
         line.put("category", request.category());
         line.put("question", request.question());
         line.put("impact_scope", request.impactScope());
         line.put("priority", request.priority());
      }
      line.put("report_digest", digest);
      return line;
   }

   private static Map<String, Object> find(List<Map<String, Object>> questions, String id) {
      for (Map<String, Object> question : questions) {
         if (id.equals(string(question.get("id")))) {
            return question;
         }
      }
      return null;
   }

   private static List<Map<String, Object>> questions(Map<String, Object> value) {
      Object raw = value.get("questions");
      if (!(raw instanceof List<?> list)) {
         throw new IllegalArgumentException("clarification report has no questions array");
      }
      List<Map<String, Object>> questions = new ArrayList<>();
      for (Object element : list) {
         questions.add(map(element));
      }
      return questions;
   }

   private static Map<String, Object> map(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         throw new IllegalArgumentException("clarification contract expected an object");
      }
      @SuppressWarnings("unchecked")
      Map<String, Object> cast = (Map<String, Object>) map;
      return cast;
   }

   private static Map<String, Object> resolution(Map<String, Object> question) {
      Object raw = question.get("resolution");
      if (raw instanceof Map<?, ?>) {
         return map(raw);
      }
      Map<String, Object> resolution = new LinkedHashMap<>();
      resolution.put("status", "open");
      question.put("resolution", resolution);
      return resolution;
   }

   private static String blockingFor(String priority, boolean confirmed) {
      if ("P0".equals(priority) && !confirmed) {
         return ClarificationValidator.BLOCKING;
      }
      return ClarificationValidator.NON_BLOCKING;
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static boolean nonBlank(String value) {
      return value != null && !value.isBlank();
   }
}
