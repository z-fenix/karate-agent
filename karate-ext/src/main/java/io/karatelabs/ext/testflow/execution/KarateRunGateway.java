package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.js.JavaInvokable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/**
 * Production {@link RunGateway} over the existing Karate runner and persisted run artifacts.
 *
 * <p>{@code suite} invokes the existing {@code Runner.suite} JSAPI function through its
 * {@link JavaInvokable} dispatch member; it does not rebuild the runner and never treats a
 * {@code formal:true} metadata flag as authorization. The exact final source bytes are re-hashed
 * before a request that declares a source digest. The settled run is persisted as a
 * TestFlow run-evidence sidecar beside the standard {@code karate-json/karate-events.jsonl};
 * {@code readEvidence} prefers that sidecar and otherwise reconstructs the same conservative
 * evidence from the standard meta/event stream.</p>
 */
public final class KarateRunGateway implements RunGateway {

   private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
   private static final Pattern STATUS_STEP = Pattern.compile(
      "(?i)^(?:match\\s+)?status\\s*(?:==|:|=)?\\s*([1-5]\\d{2})\\s*$");
   private static final String EVIDENCE_FILE = "testflow-run-evidence.json";
   private static final String META_FILE = "meta.json";
   private static final String EVENTS_FILE = "karate-json/karate-events.jsonl";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private final Path projectRoot;
   private final Path runsRoot;
   private final io.karatelabs.ext.max.jsapi.Runner runner;

   public KarateRunGateway(Path projectRoot) {
      if (projectRoot == null) {
         throw new IllegalArgumentException("projectRoot is required");
      }
      this.projectRoot = projectRoot.toAbsolutePath().normalize();
      if (!Files.isDirectory(this.projectRoot)) {
         throw new IllegalStateException("project root is not a directory: " + this.projectRoot);
      }
      this.runsRoot = this.projectRoot.resolve("runs");
      this.runner = new io.karatelabs.ext.max.jsapi.Runner(this.projectRoot);
   }

   @Override
   public RunRecord suite(SuiteRequest request) {
      if (request == null) {
         throw new IllegalArgumentException("request is required");
      }
      String sourceDigest = sourceDigest(request);
      Object function = runner.jsGet("suite");
      if (!(function instanceof JavaInvokable suite)) {
         throw new IllegalStateException("the existing Runner has no suite dispatch function");
      }
      Map<String, Object> options = new LinkedHashMap<>();
      if (!request.runId().isBlank()) {
         options.put("runId", request.runId());
      }
      if (request.dryRun()) {
         options.put("dryRun", true);
      }
      if (request.formal()) {
         options.put("formal", true);
      }
      if (!request.tags().isEmpty()) {
         options.put("tags", request.tags());
      }
      if (!request.env().isBlank()) {
         options.put("env", request.env());
      }
      if (!request.props().isEmpty()) {
         options.put("props", request.props());
      }

      Object raw;
      try {
         raw = suite.invoke(request.paths(), options);
      } catch (RuntimeException e) {
         throw new IllegalStateException("suite execution failed: " + message(e), e);
      }
      if (!(raw instanceof Map<?, ?> result)) {
         throw new IllegalStateException("the runner returned no suite result: " + raw);
      }
      String runId = text(result.get("runId"));
      if (runId.isBlank() || !RUN_ID.matcher(runId).matches()) {
         throw new IllegalStateException("the runner returned no usable run id: " + raw);
      }
      int passed = number(result.get("passed"));
      int failed = number(result.get("failed"));
      int total = number(result.get("total"));
      String terminalStatus = total == 0 ? RunEvidence.STATUS_EMPTY
         : (failed > 0 ? RunEvidence.STATUS_FAILED : RunEvidence.STATUS_PASSED);

      RunEvidence evidence = buildEvidence(request, runId, terminalStatus, sourceDigest);
      writeAtomic(runsRoot.resolve(runId).resolve(EVIDENCE_FILE), evidenceBytes(evidence));
      mergeMeta(request, runId, evidence);
      List<ArtifactRef> artifacts = artifacts(runId);
      Map<String, Object> attributes = new LinkedHashMap<>();
      attributes.put("dryRun", request.dryRun());
      attributes.put("formal", request.formal());
      attributes.put("cleanReset", request.cleanReset());
      attributes.put("channel", "runner");
      return new RunRecord(runId, RunRecord.TYPE_SUITE, request.origin(), request.mode(),
         request.target(), request.provider(), request.environment(), request.configVersion(),
         request.mockPolicy(), request.browser(), request.protocol(), sourceDigest, true,
         terminalStatus, request.dryRun(), passed, failed, total, artifacts, attributes);
   }

   @Override
   public RunEvidence readEvidence(String runId) {
      if (runId == null || !RUN_ID.matcher(runId).matches() || runId.contains("..")) {
         throw new IllegalArgumentException("invalid run id: " + runId);
      }
      Path runDirectory = runsRoot.resolve(runId);
      Path sidecar = runDirectory.resolve(EVIDENCE_FILE);
      if (Files.isRegularFile(sidecar)) {
         try {
            return MAPPER.readValue(Files.readAllBytes(sidecar), RunEvidence.class);
         } catch (Exception e) {
            throw new IllegalArgumentException("cannot read run evidence for " + runId, e);
         }
      }
      if (!Files.isRegularFile(runDirectory.resolve(META_FILE))) {
         throw new IllegalArgumentException("no persisted run evidence for " + runId);
      }
      return evidenceFromArtifacts(runId);
   }

   private String sourceDigest(SuiteRequest request) {
      Path script = resolveScript(request.paths().get(0));
      String computed = script != null && Files.isRegularFile(script)
         ? Sha256.a(read(script)) : "";
      if (!request.sourceDigest().isBlank()) {
         if (!computed.isEmpty() && !computed.equals(request.sourceDigest())) {
            throw new IllegalStateException(
               "the exact final source bytes changed before execution: " + script);
         }
         return request.sourceDigest();
      }
      return computed;
   }

   private Path resolveScript(String path) {
      if (path.startsWith("classpath:")) {
         return null;
      }
      Path candidate = Path.of(path);
      Path resolved = candidate.isAbsolute()
         ? candidate.normalize() : projectRoot.resolve(path).normalize();
      if (!resolved.startsWith(projectRoot)) {
         throw new SecurityException("suite path escapes the project root: " + path);
      }
      return resolved;
   }

   private RunEvidence buildEvidence(SuiteRequest request, String runId, String terminalStatus,
                                     String sourceDigest) {
      Events events = parseEvents(runId, request.caseId(), request.dryRun());
      Map<String, Object> attributes = new LinkedHashMap<>();
      attributes.put("dryRun", request.dryRun());
      attributes.put("formal", request.formal());
      attributes.put("channel", "runner");
      attributes.put("caseId", request.caseId());
      attributes.put("cleanReset", request.cleanReset());
      return new RunEvidence(RunEvidence.SCHEMA, runId, request.origin(), request.mode(),
         terminalStatus, true, request.dryRun(), false, request.cleanReset(), false,
         sourceDigest, request.approvedCaseDigest(),
         new RunEvidence.TargetEvidence(request.environment(), request.target(),
            request.provider(), request.navigationReached(), request.reachedUrl(), ""),
         events.selected(), events.executed(), events.assertions(), artifacts(runId),
         attributes);
   }

   private RunEvidence evidenceFromArtifacts(String runId) {
      Map<String, Object> meta = object(runsRoot.resolve(runId).resolve(META_FILE));
      String rawStatus = text(meta.get("status")).toLowerCase(java.util.Locale.ROOT);
      String terminalStatus = switch (rawStatus) {
         case "completed", "passed" -> RunEvidence.STATUS_PASSED;
         case "failed" -> RunEvidence.STATUS_FAILED;
         case "stopped" -> RunEvidence.STATUS_STOPPED;
         case "interrupted" -> RunEvidence.STATUS_INTERRUPTED;
         case "blocked" -> RunEvidence.STATUS_BLOCKED;
         case "empty" -> RunEvidence.STATUS_EMPTY;
         default -> RunEvidence.STATUS_UNKNOWN;
      };
      boolean settled = !"running".equals(rawStatus);
      boolean dryRun = bool(meta.get("dryRun"));
      String caseId = text(meta.get("caseId"));
      Events events = parseEvents(runId, caseId, dryRun);
      Map<String, Object> attributes = new LinkedHashMap<>();
      attributes.put("dryRun", dryRun);
      attributes.put("cleanReset", bool(meta.get("cleanReset")));
      attributes.put("channel", "runner");
      String sourceDigest = digestOrBlank(meta.get("sourceDigest"));
      String approvedDigest = digestOrBlank(meta.get("approvedCaseDigest"));
      String origin = text(meta.get("origin"));
      if (origin.isBlank()) {
         origin = "unknown";
      }
      return new RunEvidence(RunEvidence.SCHEMA, runId, origin, text(meta.get("mode")),
         terminalStatus, settled, dryRun, bool(meta.get("modelInvoked")),
         bool(meta.get("cleanReset")), bool(meta.get("simulated")), sourceDigest,
         approvedDigest,
         new RunEvidence.TargetEvidence(text(meta.get("environment")),
            text(meta.get("target")), text(meta.get("provider")),
            bool(meta.get("navigationReached")), text(meta.get("reachedUrl")), ""),
         events.selected(), events.executed(), events.assertions(), artifacts(runId),
         attributes);
   }

   private Events parseEvents(String runId, String caseId, boolean dryRun) {
      Path file = runsRoot.resolve(runId).resolve(EVENTS_FILE);
      List<RunEvidence.Unit> selected = new ArrayList<>();
      List<RunEvidence.Unit> executed = new ArrayList<>();
      List<RunEvidence.AssertionOutcome> outcomes = new ArrayList<>();
      if (!Files.isRegularFile(file)) {
         return new Events(selected, executed, outcomes);
      }
      List<String> lines;
      try {
         lines = Files.readAllLines(file, StandardCharsets.UTF_8);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read run event stream: " + file, e);
      }
      int anonymous = 0;
      for (String line : lines) {
         if (line.isBlank() || !line.contains("\"FEATURE_EXIT\"")) {
            continue;
         }
         Object parsed;
         try {
            parsed = Json.parseStrict(line);
         } catch (RuntimeException e) {
            continue;
         }
         if (!(parsed instanceof Map<?, ?> event)
            || !"FEATURE_EXIT".equals(text(event.get("type")))
            || !(event.get("data") instanceof Map<?, ?> data)
            || !(data.get("scenarioResults") instanceof List<?> scenarios)) {
            continue;
         }
         for (Object scenarioValue : scenarios) {
            if (!(scenarioValue instanceof Map<?, ?> scenario)) {
               continue;
            }
            List<String> assertionIds = tagValues(scenario.get("tags"), "assertion=");
            String scenarioId = tagValue(scenario.get("tags"), "scenario=");
            if (scenarioId.isBlank()) {
               scenarioId = (caseId.isBlank() ? "scenario" : caseId) + "-" + (++anonymous);
            }
            boolean skipped = Boolean.TRUE.equals(scenario.get("skipped"));
            boolean failed = Boolean.TRUE.equals(scenario.get("failed"));
            boolean passed = Boolean.TRUE.equals(scenario.get("passed"));
            String scenarioStatus = skipped ? RunEvidence.STATUS_STOPPED
               : (failed ? RunEvidence.STATUS_FAILED
                  : (passed ? RunEvidence.STATUS_PASSED : RunEvidence.STATUS_FAILED));
            boolean didExecute = !skipped && !dryRun;
            RunEvidence.Unit unit = new RunEvidence.Unit(caseId, scenarioId, true,
               didExecute, assertionIds, scenarioStatus);
            selected.add(unit);
            if (didExecute) {
               executed.add(unit);
            }
            List<StepFact> steps = assertionSteps(scenario.get("stepResults"), dryRun);
            int count = Math.min(assertionIds.size(), steps.size());
            for (int index = 0; index < count; index++) {
               String assertionId = assertionIds.get(index);
               if (assertionId.isBlank()) {
                  continue;
               }
               StepFact step = steps.get(index);
               String actual = actualOf(step.status(), step.error(), step.expected());
               outcomes.add(new RunEvidence.AssertionOutcome(assertionId, caseId, scenarioId,
                  RunEvidence.KIND_ASSERTION, step.status(), step.executed(), step.expected(),
                  actual, RunEvidence.STATUS_FAILED.equals(step.status()) ? step.text() : "",
                  ""));
            }
         }
      }
      return new Events(selected, executed, outcomes);
   }

   private static List<StepFact> assertionSteps(Object value, boolean dryRun) {
      List<StepFact> steps = new ArrayList<>();
      if (!(value instanceof List<?> results)) {
         return steps;
      }
      for (Object item : results) {
         if (!(item instanceof Map<?, ?> result)
            || !(result.get("step") instanceof Map<?, ?> step)
            || !(result.get("result") instanceof Map<?, ?> outcome)) {
            continue;
         }
         String text = (text(step.get("keyword")) + " " + text(step.get("text"))).trim()
            .replaceFirst("(?i)^(Given|When|Then|And|But)\\s+", "");
         if (!isAssertionStep(text)) {
            continue;
         }
         String status = text(outcome.get("status"));
         if (status.isBlank()) {
            status = RunEvidence.STATUS_FAILED;
         }
         steps.add(new StepFact(text, status, text(outcome.get("errorMessage")),
            expectedOf(text), !dryRun && !"skipped".equals(status)));
      }
      return steps;
   }

   private static boolean isAssertionStep(String text) {
      return text.matches("(?i)^match\\s+.*") || STATUS_STEP.matcher(text).matches();
   }

   private static String expectedOf(String text) {
      int equality = text.lastIndexOf("==");
      if (equality >= 0) {
         return unquote(text.substring(equality + 2).trim());
      }
      Matcher status = STATUS_STEP.matcher(text);
      if (status.matches()) {
         return status.group(1);
      }
      return text;
   }

   private static String actualOf(String status, String error, String expected) {
      if (RunEvidence.STATUS_PASSED.equals(status)) {
         return expected;
      }
      String actual = extract(error, "actual:");
      return actual;
   }

   private static String extract(String error, String label) {
      if (error == null || error.isBlank()) {
         return "";
      }
      for (String line : error.split("\\R")) {
         int index = line.toLowerCase(java.util.Locale.ROOT)
            .indexOf(label.toLowerCase(java.util.Locale.ROOT));
         if (index >= 0) {
            String value = line.substring(index + label.length()).trim();
            int marker = value.indexOf(" (");
            if (marker > 0) {
               value = value.substring(0, marker).trim();
            }
            while (value.startsWith("|")) {
               value = value.substring(1).trim();
            }
            return unquote(value);
         }
      }
      return "";
   }

   private static String unquote(String value) {
      String text = value.trim();
      if ((text.startsWith("'") && text.endsWith("'") && text.length() >= 2)
         || (text.startsWith("\"") && text.endsWith("\"") && text.length() >= 2)) {
         return text.substring(1, text.length() - 1);
      }
      return text;
   }

   private static String tagValue(Object tags, String prefix) {
      List<String> values = tagValues(tags, prefix);
      return values.isEmpty() ? "" : values.get(0);
   }

   private static List<String> tagValues(Object tags, String prefix) {
      List<String> values = new ArrayList<>();
      if (!(tags instanceof List<?> list)) {
         return values;
      }
      for (Object tag : list) {
         String value = text(tag);
         if (value.startsWith("@")) {
            value = value.substring(1);
         }
         if (value.startsWith(prefix)) {
            String id = value.substring(prefix.length()).trim();
            if (!id.isEmpty()) {
               values.add(id);
            }
         }
      }
      return values;
   }

   private void mergeMeta(SuiteRequest request, String runId, RunEvidence evidence) {
      Path metaPath = runsRoot.resolve(runId).resolve(META_FILE);
      Map<String, Object> meta;
      if (Files.isRegularFile(metaPath)) {
         meta = object(metaPath);
      } else {
         meta = new LinkedHashMap<>();
      }
      meta.put("origin", request.origin());
      meta.put("mode", request.mode());
      if (!request.caseId().isBlank()) {
         meta.put("caseId", request.caseId());
      }
      if (!evidence.approvedCaseDigest().isBlank()) {
         meta.put("approvedCaseDigest", evidence.approvedCaseDigest());
      }
      if (!evidence.sourceDigest().isBlank()) {
         meta.put("sourceDigest", evidence.sourceDigest());
      }
      meta.put("target", request.target());
      meta.put("provider", request.provider());
      meta.put("environment", request.environment());
      meta.put("configVersion", request.configVersion());
      meta.put("mockPolicy", request.mockPolicy());
      meta.put("browser", request.browser());
      meta.put("protocol", request.protocol());
      meta.put("navigationReached", request.navigationReached());
      meta.put("reachedUrl", request.reachedUrl());
      meta.put("cleanReset", request.cleanReset());
      meta.put("simulated", false);
      meta.put("modelInvoked", false);
      meta.put("testflowEvidence", EVIDENCE_FILE);
      byte[] bytes = Json.of(meta).toStringPretty()
         .concat("\n").getBytes(StandardCharsets.UTF_8);
      writeAtomic(metaPath, bytes);
   }

   private List<ArtifactRef> artifacts(String runId) {
      List<ArtifactRef> artifacts = new ArrayList<>();
      addArtifact(artifacts, "runs/" + runId + "/" + META_FILE);
      addArtifact(artifacts, "runs/" + runId + "/" + EVENTS_FILE);
      addArtifact(artifacts, "runs/" + runId + "/" + EVIDENCE_FILE);
      return List.copyOf(artifacts);
   }

   private void addArtifact(List<ArtifactRef> artifacts, String relative) {
      Path path = projectRoot.resolve(relative);
      if (!Files.isRegularFile(path)) {
         return;
      }
      byte[] bytes = read(path);
      artifacts.add(new ArtifactRef(relative, Sha256.a(bytes), bytes.length));
   }

   private byte[] evidenceBytes(RunEvidence evidence) {
      try {
         return (MAPPER.writeValueAsString(evidence) + "\n")
            .getBytes(StandardCharsets.UTF_8);
      } catch (RuntimeException e) {
         throw new IllegalStateException("cannot serialize run evidence", e);
      }
   }

   private static Map<String, Object> object(Path path) {
      try {
         Object parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalStateException("run artifact is not a JSON object: " + path);
         }
         Map<String, Object> copy = new LinkedHashMap<>();
         map.forEach((key, value) -> copy.put(String.valueOf(key), value));
         return copy;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read run artifact: " + path, e);
      }
   }

   private static void writeAtomic(Path target, byte[] bytes) {
      try {
         Files.createDirectories(target.getParent());
         Path temporary = Files.createTempFile(target.getParent(), ".testflow-run-", ".tmp");
         Files.write(temporary, bytes);
         try {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING,
               StandardCopyOption.ATOMIC_MOVE);
         } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
         }
      } catch (IOException e) {
         throw new UncheckedIOException("cannot write run artifact: " + target, e);
      }
   }

   private static byte[] read(Path path) {
      try {
         return Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read run artifact: " + path, e);
      }
   }

   private static String digestOrBlank(Object value) {
      String text = text(value);
      return DIGEST.matcher(text).matches() ? text : "";
   }

   private static int number(Object value) {
      return value instanceof Number number ? number.intValue() : 0;
   }

   private static boolean bool(Object value) {
      return Boolean.TRUE.equals(value)
         || (value instanceof String text && "true".equalsIgnoreCase(text.trim()));
   }

   private static String text(Object value) {
      return value instanceof String text ? text : "";
   }

   private static String message(Throwable throwable) {
      String message = throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable.getClass().getSimpleName() : message;
   }

   private record Events(List<RunEvidence.Unit> selected, List<RunEvidence.Unit> executed,
                          List<RunEvidence.AssertionOutcome> assertions) {
   }

   private record StepFact(String text, String status, String error, String expected,
                           boolean executed) {
   }
}
