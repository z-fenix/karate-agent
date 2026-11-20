package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactIO;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.js.JavaInvokable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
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
   static final String PROTOCOL_PERSISTENCE_FAILURE = "protocolEvidencePersistenceFailure";
   static final String EVIDENCE_PERSISTENCE_FAILURE = "evidencePersistenceFailure";
   /**
    * Exact runner-owned native report names. The production runner writes these beside the run
    * evidence; recording their digests here makes native reports part of the trusted run artifact
    * inventory instead of an unverifiable file discovered later by name.
    */
   private static final List<String> NATIVE_REPORT_FILES = List.of(
      "karate-summary.html", "karate-summary.json", "karate-results.json",
      "karate-timeline.html", "karate-logs.html");

   // Bound both receipts (including legacy entries) and visited closure entries (including
   // directories and ignored feature files). Match the shared export file/byte ceilings;
   // a depth-bound directory is an error, never an excuse to omit unvisited descendants.
   private static final int MAX_ARTIFACTS = ArtifactLimits.DEFAULT_MAX_FILES;
   private static final long MAX_ARTIFACT_BYTES = ArtifactLimits.DEFAULT_MAX_STAGE_OUTPUT_BYTES;
   private static final int MAX_RESOURCE_DEPTH = 12;
   private static final int ARTIFACT_READ_SECONDS = 2;
   // Two independent native suites must read concurrently. Four readers leave two further
   // slots for overlapping evidence reads or stalled providers, without unbounded threads.
   private static final int ARTIFACT_READERS = 4;
   private static final int ARTIFACT_READ_QUEUE = 32;
   // Eight queued waves at the two-second execution bound, plus one scheduling wave.
   // Queue wait is separate: a queued read does not spend its running-I/O deadline.
   private static final int ARTIFACT_QUEUE_SECONDS =
      (ARTIFACT_READ_QUEUE / ARTIFACT_READERS + 1) * ARTIFACT_READ_SECONDS;
   // Cancellation is best-effort. Only a running callable owns a permit and it retains
   // that permit until actual exit; cancelled-before-start and rejected tasks own none.
   private static final Semaphore ARTIFACT_READER = new Semaphore(ARTIFACT_READERS);
   private static final ThreadPoolExecutor ARTIFACT_READS = new ThreadPoolExecutor(
      ARTIFACT_READERS, ARTIFACT_READERS, 0, TimeUnit.SECONDS,
      new ArrayBlockingQueue<>(ARTIFACT_READ_QUEUE), task -> {
         Thread thread = new Thread(task, "testflow-artifact-reader");
         thread.setDaemon(true);
         return thread;
      }, new ThreadPoolExecutor.AbortPolicy());

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private final Path projectRoot;
   private final Path projectRootReal;
   private final Path runsRoot;
   private final io.karatelabs.ext.max.jsapi.Runner runner;
   private final RunObservation.Adapter observationAdapter;
   private final Consumer<Path> beforeArtifactOpen;
   private final Consumer<Path> afterArtifactOpen;

   public KarateRunGateway(Path projectRoot) {
      this(projectRoot, (request, runId, sourceDigest) -> RunObservation.unsupported());
   }

   KarateRunGateway(Path projectRoot, RunObservation.Adapter observationAdapter) {
      this(projectRoot, observationAdapter, path -> { });
   }

   /** An open-boundary observer has no authority to supply bytes or bypass validation. */
   KarateRunGateway(Path projectRoot, RunObservation.Adapter observationAdapter,
                    Consumer<Path> beforeArtifactOpen) {
      this(projectRoot, observationAdapter, beforeArtifactOpen, path -> { });
   }

   KarateRunGateway(Path projectRoot, RunObservation.Adapter observationAdapter,
                    Consumer<Path> beforeArtifactOpen, Consumer<Path> afterArtifactOpen) {
      if (projectRoot == null) {
         throw new IllegalArgumentException("projectRoot is required");
      }
      this.projectRoot = projectRoot.toAbsolutePath().normalize();
      if (!Files.isDirectory(this.projectRoot)) {
         throw new IllegalStateException("project root is not a directory: " + this.projectRoot);
      }
      try {
         this.projectRootReal = this.projectRoot.toRealPath();
      } catch (IOException e) {
         throw new UncheckedIOException("cannot resolve project root: " + this.projectRoot, e);
      }
      this.runsRoot = this.projectRoot.resolve("runs");
      this.runner = new io.karatelabs.ext.max.jsapi.Runner(this.projectRoot);
      this.observationAdapter = java.util.Objects.requireNonNull(observationAdapter,
         "observationAdapter");
      this.beforeArtifactOpen = java.util.Objects.requireNonNull(beforeArtifactOpen,
         "beforeArtifactOpen");
      this.afterArtifactOpen = java.util.Objects.requireNonNull(afterArtifactOpen,
         "afterArtifactOpen");
      if (observationAdapter instanceof ProtocolRunCapture capture) runner.withRunListener(capture);
      else if (observationAdapter instanceof RunnerFormalObservationAdapter capture) runner.withRunListener(capture);
   }

   @Override
   public RunRecord suite(SuiteRequest request) {
      if (request == null) {
         throw new IllegalArgumentException("request is required");
      }
      SourceFile source = verifySource(request);
      if (source.path() != null && source.path().getFileName().toString().endsWith(".js")) {
         try {
            SourceBinding.jsHeader(read(source.path()));
         } catch (RuntimeException e) {
            throw new IllegalArgumentException(
               "invalid Web check header before execution: " + message(e), e);
         }
      }
      requireArtifactFilesystem();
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

      RunObservation observation = RunObservation.unsupported();
      Map<String, Object> attributes = new LinkedHashMap<>();
      List<ArtifactRef> artifacts;
      try {
         observation = RunObservation.from(observationAdapter, request, runId, source.digest());
         if (observationAdapter instanceof ProtocolRunCapture capture) {
            writeAtomic(runsRoot.resolve(runId).resolve("testflow-native-protocol.json"), MAPPER.writeValueAsBytes(capture.proof(runId)));
         }
         if (observationAdapter instanceof RunnerFormalObservationAdapter capture && source.path() != null) {
            byte[] sourceBytes = read(source.path());
            if (!Sha256.a(sourceBytes).equals(source.digest())) throw new SecurityException("transport source changed during run");
            var receipt = capture.transportReceipt(request, runId, sourceBytes);
            if (!receipt.isEmpty()) {
               writeAtomic(runsRoot.resolve(runId).resolve("testflow-source.feature"), sourceBytes);
               writeAtomic(runsRoot.resolve(runId).resolve("testflow-native-transport.json"), MAPPER.writeValueAsBytes(receipt));
            }
         }
         // Finalize meta before capturing its digest in the run evidence inventory.
         mergeMeta(request, runId, source, observation);
         RunEvidence evidence = buildEvidence(request, runId, terminalStatus, source, observation);
         writeAtomic(runsRoot.resolve(runId).resolve(EVIDENCE_FILE), evidenceBytes(evidence));
         artifacts = artifacts(runId);
      } catch (RuntimeException e) {
         if (total == 0) throw e;
         // The actual native Runner has already returned terminal totals. Observation and
         // native persistence are fallible too, for REST as well as protocols. Return the real
         // terminal identity/totals so the formal owner settles before completion discloses the
         // gap. An incomplete inventory is neither business proof nor permission to retry.
         attributes.put(EVIDENCE_PERSISTENCE_FAILURE, message(e));
         if (observationAdapter instanceof ProtocolRunCapture) {
            attributes.put(PROTOCOL_PERSISTENCE_FAILURE, message(e));
         }
         artifacts = List.of();
         observation = RunObservation.unsupported();
      }
      attributes.put("dryRun", request.dryRun());
      attributes.put("formal", request.formal());
      attributes.put("observation", observation.observed() ? "observed" : "unsupported");
      attributes.put("cleanReset", observation.observed() && observation.cleanReset());
      attributes.put("channel", "runner");
      return new RunRecord(runId, RunRecord.TYPE_SUITE, request.origin(), request.mode(),
         request.target(), request.provider(), request.environment(), request.configVersion(),
         request.mockPolicy(), request.browser(), request.protocol(), source.digest(), true,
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

   /**
    * A declared source digest can only bind exactly one confined regular source file. Missing,
    * directory, classpath and multi-path requests cannot inherit the claimed digest.
    */
   private SourceFile verifySource(SuiteRequest request) {
      boolean declared = !request.sourceDigest().isBlank();
      if (declared) {
         if (request.paths().size() != 1) {
            throw new IllegalArgumentException(
               "a declared source digest requires exactly one source path");
         }
         String path = request.paths().get(0);
         if (path.startsWith("classpath:")) {
            throw new IllegalArgumentException(
               "a declared source digest cannot bind a classpath source");
         }
         Path source = confinedRegularFile(path);
         String actual = Sha256.a(read(source));
         if (!actual.equals(request.sourceDigest())) {
            throw new IllegalStateException(
               "the exact final source bytes changed before execution: " + source);
         }
         return new SourceFile(source, actual);
      }
      if (request.paths().size() == 1 && !request.paths().get(0).startsWith("classpath:")) {
         try {
            Path source = confinedRegularFile(request.paths().get(0));
            return new SourceFile(source, Sha256.a(read(source)));
         } catch (RuntimeException ignored) {
            // No declared digest and no single confined regular file: no source binding.
         }
      }
      return new SourceFile(null, "");
   }

   private Path confinedRegularFile(String path) {
      Path candidate = Path.of(path);
      Path resolved = candidate.isAbsolute()
         ? candidate.normalize() : projectRoot.resolve(path).normalize();
      Path real;
      try {
         real = resolved.toRealPath();
      } catch (IOException e) {
         throw new IllegalArgumentException("source file is missing: " + path, e);
      }
      if (!real.startsWith(projectRootReal)) {
         throw new SecurityException("source file escapes the project root: " + path);
      }
      if (!Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
         throw new IllegalArgumentException("source path is not a regular file: " + path);
      }
      return real;
   }

   private RunEvidence buildEvidence(SuiteRequest request, String runId, String terminalStatus,
                                     SourceFile source, RunObservation observation) {
      Events events = parseEvents(runId, request.caseId(), request.dryRun());
      if (request.dryRun()) {
         events = withJsHeaderSelection(events, source, request.caseId());
      }
      Map<String, Object> attributes = new LinkedHashMap<>();
      attributes.put("dryRun", request.dryRun());
      attributes.put("formal", request.formal());
      attributes.put("channel", "runner");
      attributes.put("caseId", request.caseId());
      attributes.put("observation", observation.observed() ? "observed" : "unsupported");
      attributes.put("cleanReset", observation.observed() && observation.cleanReset());
      attributes.put("browser", request.browser());
      attributes.put("protocol", request.protocol());
      attributes.put("configVersion", request.configVersion());
      attributes.put("environment", request.environment());
      attributes.put("provider", request.provider());
      attributes.put("target", request.target());
      RunEvidence.TargetEvidence target = observation.observed()
         ? new RunEvidence.TargetEvidence(observation.environment(), observation.target(),
            observation.provider(), observation.navigationReached(), observation.reachedUrl(), "")
         : RunEvidence.TargetEvidence.none();
      // A dry run is inventory, never observation: its evidence identity is the requested
      // dry-run origin and exact approved-case binding, not an unsupported live observation.
      String evidenceOrigin = request.dryRun() ? SuiteRequest.ORIGIN_DRY_RUN
         : observation.origin();
      String evidenceMode = request.dryRun() ? request.mode() : observation.mode();
      String approvedCaseDigest = request.dryRun() ? request.approvedCaseDigest()
         : observation.approvedCaseDigest();
      return new RunEvidence(RunEvidence.SCHEMA, runId, evidenceOrigin, evidenceMode,
         terminalStatus, true, request.dryRun(), false,
         observation.observed() && observation.cleanReset(), false, source.digest(),
         approvedCaseDigest, target, events.selected(), events.executed(),
         observationAdapter instanceof ProtocolRunCapture capture ? capture.assertions() : events.assertions(),
         artifacts(runId), attributes);
   }

   /**
    * Canonical Web {@code .js} checks are wrapped as a synthetic feature whose runner tags do not
    * carry the check header's scenario/assertion ids. For a dry run only, the header identities
    * supply selection for static accounting; they never create executed or passed assertion
    * evidence.
    */
   private Events withJsHeaderSelection(Events events, SourceFile source, String caseId) {
      if (source.path() == null
         || !source.path().getFileName().toString().endsWith(".js")) {
         return events;
      }
      SourceBinding.JsHeader header = SourceBinding.jsHeader(read(source.path()));
      if (header.scenarioId().isBlank() || header.assertionIds().isEmpty()) {
         return events;
      }
      // The JS runner sees one synthetic scenario; the approved check header is the only
      // selection identity. It supplies dry-run inventory, never executed/passed evidence.
      List<RunEvidence.Unit> selected = new ArrayList<>();
      selected.add(new RunEvidence.Unit(caseId, header.scenarioId(), true, false,
         header.assertionIds(), RunEvidence.STATUS_STOPPED));
      return new Events(selected, events.executed(), events.assertions());
   }

   private RunEvidence evidenceFromArtifacts(String runId) {
      Map<String, Object> meta = object(runsRoot.resolve(runId).resolve(META_FILE));
      String rawStatus = text(meta.get("status")).toLowerCase(Locale.ROOT);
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
      RunObservation observation = observationFromMeta(meta);
      Map<String, Object> attributes = new LinkedHashMap<>();
      attributes.put("dryRun", dryRun);
      attributes.put("formal", bool(meta.get("formal")));
      attributes.put("observation", observation.observed() ? "observed" : "unsupported");
      attributes.put("cleanReset", observation.observed() && observation.cleanReset());
      attributes.put("channel", "runner");
      RunEvidence.TargetEvidence target = observation.observed()
         ? new RunEvidence.TargetEvidence(observation.environment(), observation.target(),
            observation.provider(), observation.navigationReached(), observation.reachedUrl(), "")
         : RunEvidence.TargetEvidence.none();
      return new RunEvidence(RunEvidence.SCHEMA, runId, observation.origin(),
         observation.mode(), terminalStatus, settled, dryRun, bool(meta.get("modelInvoked")),
         observation.observed() && observation.cleanReset(), bool(meta.get("simulated")),
         digestOrBlank(meta.get("sourceDigest")), observation.approvedCaseDigest(), target,
         events.selected(), events.executed(), events.assertions(), artifacts(runId),
         attributes);
   }

   private static RunObservation observationFromMeta(Map<String, Object> meta) {
      if (!"observed".equals(text(meta.get("observation")))) {
         return RunObservation.unsupported();
      }
      try {
         return RunObservation.observed(text(meta.get("origin")), text(meta.get("mode")),
            digestOrBlank(meta.get("approvedCaseDigest")), text(meta.get("target")),
            text(meta.get("provider")), text(meta.get("environment")),
            bool(meta.get("navigationReached")), text(meta.get("reachedUrl")),
            bool(meta.get("cleanReset")));
      } catch (RuntimeException e) {
         return RunObservation.unsupported();
      }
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
      if (!actual.isBlank()) return actual;
      // The native Runner's scalar Match failure has no "actual:" label. Accept only
      // its exact top-level EQUALS shape and corroborate the recorded expected literal
      // against the saved assertion. Nested/object/multiline failures remain incomplete.
      if (error != null) {
         Matcher scalar = Pattern.compile("(?s)^match failed: EQUALS\\R\\s*\\$ \\| not equal \\((STRING|NUMBER|BOOLEAN|NULL):(STRING|NUMBER|BOOLEAN|NULL)\\)\\R\\s*([^\\r\\n]+)\\R\\s*([^\\r\\n]+)\\s*$").matcher(error.trim());
         if (scalar.matches() && unquote(scalar.group(4)).equals(expected)) {
            return unquote(scalar.group(3));
         }
      }
      return "";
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

   private void mergeMeta(SuiteRequest request, String runId, SourceFile source,
                          RunObservation observation) {
      Path metaPath = runsRoot.resolve(runId).resolve(META_FILE);
      Map<String, Object> meta;
      if (Files.isRegularFile(metaPath)) {
         meta = object(metaPath);
      } else {
         meta = new LinkedHashMap<>();
      }
      if (!request.caseId().isBlank()) {
         meta.put("caseId", request.caseId());
      }
      if (!source.digest().isBlank()) {
         meta.put("sourceDigest", source.digest());
      }
      meta.put("observation", observation.observed() ? "observed" : "unsupported");
      meta.put("origin", observation.origin());
      meta.put("mode", observation.mode());
      if (!observation.approvedCaseDigest().isBlank()) {
         meta.put("approvedCaseDigest", observation.approvedCaseDigest());
      } else {
         meta.remove("approvedCaseDigest");
      }
      if (observation.observed()) {
         meta.put("target", observation.target());
         meta.put("provider", observation.provider());
         meta.put("environment", observation.environment());
         meta.put("navigationReached", observation.navigationReached());
         meta.put("reachedUrl", observation.reachedUrl());
         meta.put("cleanReset", observation.cleanReset());
      } else {
         meta.put("target", "");
         meta.put("provider", "");
         meta.put("environment", "");
         meta.put("navigationReached", false);
         meta.put("reachedUrl", "");
         meta.put("cleanReset", false);
      }
      Map<String, Object> configuration = new LinkedHashMap<>();
      configuration.put("target", request.target());
      configuration.put("provider", request.provider());
      configuration.put("environment", request.environment());
      configuration.put("configVersion", request.configVersion());
      configuration.put("mockPolicy", request.mockPolicy());
      configuration.put("browser", request.browser());
      configuration.put("protocol", request.protocol());
      meta.put("configuration", configuration);
      meta.put("simulated", false);
      meta.put("modelInvoked", false);
      meta.put("testflowEvidence", EVIDENCE_FILE);
      byte[] bytes = Json.of(meta).toStringPretty()
         .concat("\n").getBytes(StandardCharsets.UTF_8);
      writeAtomic(metaPath, bytes);
   }

   private void requireArtifactFilesystem() {
      Path directory = ArtifactIO.confined(projectRootReal, Path.of("runs"));
      try {
         Files.createDirectories(directory);
         try (var handle = Files.newDirectoryStream(directory)) {
            if (!(handle instanceof SecureDirectoryStream<?>)
               || !Files.getFileStore(directory).supportsFileAttributeView(PosixFileAttributeView.class)) {
               throw new IllegalStateException("Runner evidence requires secure directory handles and POSIX permissions");
            }
         }
         Path probe = Files.createTempDirectory(directory, "testflow-fs-",
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
         Path source = runsRoot.resolve(probe.getFileName()).resolve("source");
         try {
            byte[] check = {1};
            Files.write(source, check, StandardOpenOption.CREATE_NEW);
            byte[] observed = readOwnedArtifact(source, artifactAttributes(source), ARTIFACT_READS, false);
            if (!java.util.Arrays.equals(check, observed))
               throw new IllegalStateException("Runner evidence filesystem returned different bytes before execution");
         } finally {
            Files.deleteIfExists(source);
            Files.deleteIfExists(probe);
         }
      } catch (IOException | UnsupportedOperationException e) {
         throw new IllegalStateException("Runner evidence filesystem check failed before execution", e);
      }
   }

   private List<ArtifactRef> artifacts(String runId) {
      if (runId == null || !RUN_ID.matcher(runId).matches() || runId.contains("..")) {
         throw new SecurityException("invalid artifact run id: " + runId);
      }
      List<ArtifactRef> artifacts = new ArrayList<>();
      addArtifact(artifacts, "runs/" + runId + "/" + META_FILE);
      addArtifact(artifacts, "runs/" + runId + "/" + EVENTS_FILE);
      addArtifact(artifacts, "runs/" + runId + "/" + EVIDENCE_FILE);
      addArtifact(artifacts, "runs/" + runId + "/testflow-native-protocol.json");
      addArtifact(artifacts, "runs/" + runId + "/testflow-native-transport.json");
      addArtifact(artifacts, "runs/" + runId + "/testflow-source.feature");
      for (String name : NATIVE_REPORT_FILES) {
         addArtifact(artifacts, "runs/" + runId + "/" + name);
      }
      List<String> closure = new ArrayList<>();
      String prefix = "runs/" + runId + "/";
      int[] visited = {0};
      if (artifactAttributes(projectRoot.resolve(prefix + "index.html")) != null) {
         closure.add(prefix + "index.html");
         visited[0]++;
      }
      collectClosure(prefix + "feature-html", 1, closure, visited);
      collectClosure(prefix + "res", MAX_RESOURCE_DEPTH, closure, visited);
      collectClosure(prefix + "embeds", 1, closure, visited);
      closure.sort(String::compareTo);
      for (String relative : closure) {
         int before = artifacts.size();
         addArtifact(artifacts, relative);
         if (artifacts.size() == before) {
            throw new IllegalStateException("enumerated native artifact disappeared: " + relative);
         }
      }
      return List.copyOf(artifacts);
   }

   private void collectClosure(String relative, int maxDepth, List<String> closure, int[] visited) {
      Path directory = projectRoot.resolve(relative);
      BasicFileAttributes attributes = artifactAttributes(directory);
      if (attributes == null) return;
      if (!attributes.isDirectory()) {
         throw new IllegalStateException("native report directory is not a directory: " + relative);
      }
      try (var paths = Files.walk(directory, maxDepth)) {
         var iterator = paths.iterator();
         while (iterator.hasNext()) {
            Path path = iterator.next();
            if (++visited[0] > MAX_ARTIFACTS) {
               throw new IllegalStateException("native report enumeration exceeds " + MAX_ARTIFACTS);
            }
            BasicFileAttributes entry = artifactAttributes(path);
            if (entry == null) throw new IllegalStateException("native report entry disappeared: " + path);
            if (entry.isDirectory()) {
               if (!path.equals(directory) && directory.relativize(path).getNameCount() >= maxDepth) {
                  throw new IllegalStateException("native report directory at depth bound: " + path);
               }
            } else if (!entry.isRegularFile()) {
               throw new IllegalStateException("native report entry is not a regular file: " + path);
            } else if (!relative.endsWith("/feature-html") || path.getFileName().toString().endsWith(".html")) {
               closure.add(projectRoot.relativize(path).toString().replace('\\', '/'));
            }
         }
      } catch (IOException | UncheckedIOException e) {
         throw new IllegalStateException("cannot enumerate native report closure: " + relative, e);
      }
   }

   private void addArtifact(List<ArtifactRef> artifacts, String relative) {
      Path path = projectRoot.resolve(relative);
      BasicFileAttributes attributes = artifactAttributes(path);
      if (attributes == null) return;
      if (!attributes.isRegularFile()) {
         throw new IllegalStateException("run artifact is not a regular file: " + relative);
      }
      if (artifacts.stream().anyMatch(ref -> ref.path().equals(relative))) {
         throw new IllegalStateException("duplicate run artifact: " + relative);
      }
      if (artifacts.size() >= MAX_ARTIFACTS || attributes.size() > MAX_ARTIFACT_BYTES) {
         throw new IllegalStateException("run artifact count or byte limit exceeded: " + relative);
      }
      byte[] bytes = readOwnedArtifact(path, attributes);
      artifacts.add(new ArtifactRef(relative, Sha256.a(bytes), bytes.length));
   }

   private byte[] readOwnedArtifact(Path path, BasicFileAttributes expected) {
      return readOwnedArtifact(path, expected, ARTIFACT_READS);
   }

   private byte[] readOwnedArtifact(Path path, BasicFileAttributes expected, ExecutorService executor) {
      return readOwnedArtifact(path, expected, executor, true);
   }

   private byte[] readOwnedArtifact(Path path, BasicFileAttributes expected, ExecutorService executor,
                                    boolean notifyObservers) {
      try {
         if (executor instanceof ThreadPoolExecutor pool) pool.purge();
         CountDownLatch started = new CountDownLatch(1);
         long[] startedAt = {0}; // published to the waiting caller by the start latch
         var task = executor.submit(() -> {
            startedAt[0] = System.nanoTime();
            started.countDown();
            if (!ARTIFACT_READER.tryAcquire(ARTIFACT_READ_SECONDS, TimeUnit.SECONDS)) {
               throw new IllegalStateException("artifact reader unavailable after bounded wait: " + path);
            }
            try { return readPinnedArtifact(path, expected, notifyObservers); }
            finally { ARTIFACT_READER.release(); }
         });
         try {
            if (!started.await(ARTIFACT_QUEUE_SECONDS, TimeUnit.SECONDS)) {
               task.cancel(true);
               throw new IllegalStateException("artifact reader queue wait timed out: " + path);
            }
            long remaining = TimeUnit.SECONDS.toNanos(ARTIFACT_READ_SECONDS)
               - (System.nanoTime() - startedAt[0]);
            return task.get(Math.max(0, remaining), TimeUnit.NANOSECONDS);
         } catch (TimeoutException e) {
            task.cancel(true);
            throw new IllegalStateException("artifact open/read timed out: " + path, e);
         } catch (InterruptedException e) {
            task.cancel(true);
            throw e;
         } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException failure) throw failure;
            throw new IllegalStateException("cannot securely read run artifact: " + path, e.getCause());
         } finally {
            if (task.isCancelled() && executor instanceof ThreadPoolExecutor pool) pool.purge();
         }
      } catch (RejectedExecutionException e) {
         throw new IllegalStateException("artifact reader rejected task: " + path, e);
      } catch (InterruptedException e) {
         Thread.currentThread().interrupt();
         throw new IllegalStateException("artifact read interrupted: " + path, e);
      }
   }

   private byte[] readPinnedArtifact(Path path, BasicFileAttributes expected, boolean notifyObservers) {
      Path relative = projectRoot.relativize(path);
      Path owned = projectRootReal.resolve(relative.subpath(0, 2));
      Path nested = relative.subpath(2, relative.getNameCount());
      try (var anchor = Files.newDirectoryStream(owned.getRoot())) {
         if (!(anchor instanceof SecureDirectoryStream<Path> secure)) {
            throw new SecurityException("provider cannot securely open run artifacts: " + path);
         }
         return withArtifactDirectory(secure, owned.getRoot().relativize(owned), ownedDirectory ->
            withArtifactDirectory(ownedDirectory, nested.getParent(), parent ->
               readBoundArtifact(ownedDirectory, parent, nested.getFileName(), owned, path, expected, notifyObservers)));
      } catch (IOException | UnsupportedOperationException e) {
         throw new SecurityException("cannot open confined run artifact: " + path, e);
      }
   }

   private byte[] withArtifactDirectory(SecureDirectoryStream<Path> directory, Path relative,
                                       ArtifactDirectoryRead read) throws IOException {
      if (relative == null) return read.apply(directory);
      Path component = relative.getName(0);
      BasicFileAttributes before = directory.getFileAttributeView(component,
         BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS).readAttributes();
      if (!before.isDirectory() || before.isSymbolicLink() || before.fileKey() == null) {
         throw new SecurityException("unsafe directory in artifact handle chain: " + component);
      }
      try (var child = directory.newDirectoryStream(component, LinkOption.NOFOLLOW_LINKS)) {
         BasicFileAttributes opened = child.getFileAttributeView(BasicFileAttributeView.class).readAttributes();
         if (!opened.isDirectory() || !before.fileKey().equals(opened.fileKey())) {
            throw new SecurityException("artifact directory identity changed: " + component);
         }
         return relative.getNameCount() == 1 ? read.apply(child)
            : withArtifactDirectory(child, relative.subpath(1, relative.getNameCount()), read);
      }
   }

   @FunctionalInterface
   private interface ArtifactDirectoryRead {
      byte[] apply(SecureDirectoryStream<Path> directory) throws IOException;
   }

   private byte[] readBoundArtifact(SecureDirectoryStream<Path> ownedDirectory,
                                    SecureDirectoryStream<Path> parent, Path leaf,
                                    Path owned, Path path, BasicFileAttributes expected,
                                    boolean notifyObservers) throws IOException {
      var sourceView = parent.getFileAttributeView(leaf, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
      BasicFileAttributes before = sourceView.readAttributes();
      requireSameArtifact(expected, before, path);
      Path privateDirectory;
      try {
         privateDirectory = Files.createTempDirectory(owned, ".testflow-artifact-",
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
      } catch (IOException | UnsupportedOperationException e) {
         throw new SecurityException("cannot create private artifact binding directory: " + path, e);
      }
      Path privateName = privateDirectory.getFileName();
      Path boundName = privateDirectory.getFileSystem().getPath("artifact");
      try {
         try (var binding = ownedDirectory.newDirectoryStream(privateName, LinkOption.NOFOLLOW_LINKS)) {
            try {
               var permissions = binding.getFileAttributeView(PosixFileAttributeView.class);
               if (permissions == null) {
                  throw new SecurityException("provider cannot verify private binding permissions: " + path);
               }
               var attributes = permissions.readAttributes();
               var created = Files.readAttributes(privateDirectory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
               if (!attributes.isDirectory() || attributes.fileKey() == null
                  || !attributes.fileKey().equals(created.fileKey())
                  || !attributes.permissions().equals(PosixFilePermissions.fromString("rwx------"))) {
                  throw new SecurityException("private artifact binding directory is not isolated: " + path);
               }
               if (notifyObservers) beforeArtifactOpen.accept(path);
               // The link syscall binds one inode. Validate that inode before opening it;
               // subsequent source-name swaps cannot redirect the controlled binding name.
               // The 0700 directory excludes other users, not another writer under our own
               // account (which can also rewrite the persisted receipts themselves).
               Files.createLink(privateDirectory.resolve(boundName), path);
               var boundView = binding.getFileAttributeView(boundName, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
               requireSameArtifact(before, boundView.readAttributes(), path);
               try (var channel = binding.newByteChannel(boundName, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
                    var input = Channels.newInputStream(channel)) {
                  if (notifyObservers) afterArtifactOpen.accept(path);
                  byte[] bytes = input.readNBytes((int) MAX_ARTIFACT_BYTES + 1);
                  if (bytes.length > MAX_ARTIFACT_BYTES || bytes.length != before.size()) {
                     throw new SecurityException("run artifact bytes changed or exceeded limit: " + path);
                  }
                  requireSameArtifact(before, boundView.readAttributes(), path);
                  requireSameArtifact(before, sourceView.readAttributes(), path);
                  requireSameArtifact(before, artifactAttributes(path), path);
                  return bytes;
               }
            } finally {
               try { binding.deleteFile(boundName); }
               catch (NoSuchFileException ignored) { /* no link was created */ }
            }
         } finally {
            ownedDirectory.deleteDirectory(privateName);
         }
      } catch (IOException | UnsupportedOperationException e) {
         throw new SecurityException("cannot create/read/clean private hard-link binding: " + path, e);
      }
   }

   private static void requireSameArtifact(BasicFileAttributes expected, BasicFileAttributes actual, Path path) {
      if (expected == null || actual == null || expected.fileKey() == null
         || !actual.isRegularFile() || actual.isSymbolicLink()
         || !expected.fileKey().equals(actual.fileKey()) || expected.size() != actual.size()
         || !expected.lastModifiedTime().equals(actual.lastModifiedTime())) {
         throw new SecurityException("run artifact identity changed or is unavailable: " + path);
      }
   }

   /** Missing is allowed; unsafe, unresolvable or uninspectable is not missing. */
   private BasicFileAttributes artifactAttributes(Path path) {
      if (!path.startsWith(projectRoot) || !path.normalize().equals(path)) {
         throw new SecurityException("run artifact escapes its owned run: " + path);
      }
      Path relative = projectRoot.relativize(path);
      if (relative.getNameCount() < 2 || !"runs".equals(relative.getName(0).toString())
         || !RUN_ID.matcher(relative.getName(1).toString()).matches()
         || relative.getName(1).toString().contains("..")) {
         throw new SecurityException("run artifact has no owned run: " + path);
      }
      Path owned = projectRoot.resolve(relative.subpath(0, 2));
      Path current = projectRoot;
      BasicFileAttributes attributes = null;
      try {
         for (Path component : relative) {
            current = current.resolve(component);
            attributes = Files.readAttributes(current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attributes.isSymbolicLink()) {
               throw new SecurityException("symbolic link in run artifact path: " + current);
            }
         }
         if (!path.toRealPath().startsWith(owned.toRealPath())) {
            throw new SecurityException("run artifact resolves outside its owned run: " + path);
         }
         return attributes;
      } catch (NoSuchFileException e) {
         return null;
      } catch (IOException e) {
         throw new IllegalStateException("cannot inspect run artifact: " + path, e);
      }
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

   private record SourceFile(Path path, String digest) {
   }

   private record StepFact(String text, String status, String error, String expected,
                           boolean executed) {
   }
}
