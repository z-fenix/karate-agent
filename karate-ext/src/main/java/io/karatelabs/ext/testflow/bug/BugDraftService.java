package io.karatelabs.ext.testflow.bug;

import io.karatelabs.common.Json;
import io.karatelabs.ext.agent.llm.SecretRedactor;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Creates and locally persists product Bug drafts from formal-run evidence.
 *
 * <p>Creation is gated by {@link BugEvidenceGate}; every rejected bundle returns {@link
 * Optional#empty()} rather than a degraded draft. Accepted drafts are local only:
 * {@code status=draft}, {@code severity/priority=UNTRIAGED}, {@code owner} and
 * {@code externalTrackerKey} unset. JSON, Markdown and artifact links are redacted while
 * {@code secret://} references remain usable. No tracker, notification, network write, release
 * decision or rule-library update is performed.</p>
 */
public final class BugDraftService {

   public static final String BUGS_SCHEMA = "karate-test-flow-bugs/v1";
   public static final String BUGS_FILE = "bugs/bugs.json";

   private static final SecretRedactor SECRETS = new SecretRedactor(Map::of);
   private static final Pattern ASSIGNED_SECRET = Pattern.compile(
      "(?i)(\\b(?:token|password|passwd|secret|api[_-]?key)\\s*[=:]\\s*)[^\\s&,;]+");
   private static final Pattern SECRET_REFERENCE =
      Pattern.compile("secret://[A-Za-z0-9._~:/@+-]+");
   private static final int FINGERPRINT_PREFIX = 12;

   private final BugEvidenceGate gate;

   public BugDraftService() {
      this(new BugEvidenceGate());
   }

   BugDraftService(BugEvidenceGate gate) {
      this.gate = Objects.requireNonNull(gate, "gate");
   }

   /**
    * Returns a draft only when the exact formal product-defect gate passes. Any missing, stale,
    * authoring/dry-run/mock-only or otherwise untrustworthy evidence yields an empty result.
    */
   public Optional<BugDraft> create(BugEvidence evidence) {
      if (!gate.validate(evidence).isEmpty()) {
         return Optional.empty();
      }
      RunEvidence.AssertionOutcome outcome = BugEvidenceGate.failedOutcome(evidence);
      if (outcome == null) {
         return Optional.empty();
      }
      RunEvidence run = evidence.formalRun();
      AutomationManifest manifest = evidence.manifest();
      String failureMessage = join(outcome.failedStep(), outcome.expected(), outcome.actual());
      String fingerprint = fingerprint(evidence, outcome);
      String bugId = "BUG-" + fingerprint.substring(0, FINGERPRINT_PREFIX)
         .toUpperCase(Locale.ROOT);
      List<String> criteria = evidence.approvedCase().metadataStrings("requirementCriteria");
      if (criteria.isEmpty()) {
         criteria = manifest.requirementCriteria();
      }
      List<String> steps = reproductionSteps(evidence.approvedCase().steps());
      String scenario = text(outcome.scenarioStableId());
      String title = evidence.approvedCase().caseId() + "｜"
         + evidence.approvedCase().title() + "｜" + scenario + "｜" + outcome.assertionId();
      String mockDisclosure = "none (real provider " + run.target().provider() + ")";
      BugDraft draft = new BugDraft(BugDraft.SCHEMA, redact(bugId), redact(fingerprint),
         BugDraft.STATUS_DRAFT, evidence.diagnosis().classification().wire(), redact(title),
         redact(failureMessage), redactAll(criteria), redact(evidence.approvedCase().caseId()),
         redact(evidence.approvedCase().priority()), redact(manifest.scriptRef()),
         redact(scenario), redact(outcome.failedStep()), redact(outcome.assertionId()),
         redact(run.runId()), "formal", redact(evidence.firstSeen()),
         redact(evidence.lastSeen()), redactAll(evidence.regressionHistory()),
         redact(run.target().environment()), redact(run.target().url()),
         redact(run.target().provider()),
         redact(evidence.approvedCase().metadataText("protocol")), "",
         redact(mockDisclosure), redact(evidence.approvedCase().preconditions()),
         redactAll(steps), redact(automationReference(evidence)), redact(outcome.expected()),
         redact(outcome.actual()), redact(failureMessage), redactEvidence(evidence.evidence()),
         redactAll(evidence.suppressionDisclosures()), BugDraft.UNTRIAGED, BugDraft.UNTRIAGED,
         null, null, redactAuxiliary(evidence.auxiliary()));
      return Optional.of(draft);
   }

   /**
    * Writes the redacted aggregate {@code bugs/bugs.json} and one {@code BUG-*.md} draft. Existing
    * entries with the same fingerprint keep their first/last seen history and any human-filled
    * owner/tracker key; no external system is touched.
    */
   public List<ArtifactRef> save(Workspace workspace, BugDraft draft) {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(draft, "draft");
      List<Map<String, Object>> bugs = loadBugs(workspace);
      Map<String, Object> value = draft.toMap();
      boolean replaced = false;
      for (int index = 0; index < bugs.size(); index++) {
         Map<String, Object> existing = bugs.get(index);
         if (!draft.fingerprint().equals(existing.get("fingerprint"))) {
            continue;
         }
         value.put("firstSeen", earliest(string(existing.get("firstSeen")),
            string(value.get("firstSeen"))));
         value.put("lastSeen", latest(string(existing.get("lastSeen")),
            string(value.get("lastSeen"))));
         value.put("regressionHistory", history(existing.get("regressionHistory"),
            value.get("regressionHistory")));
         value.put("owner", existing.get("owner"));
         value.put("externalTrackerKey", existing.get("externalTrackerKey"));
         bugs.set(index, value);
         replaced = true;
         break;
      }
      if (!replaced) {
         bugs.add(value);
      }
      bugs.sort(Comparator.comparing(bug -> string(bug.get("bugId"))));
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("schema", BUGS_SCHEMA);
      document.put("bugs", bugs);
      List<ArtifactRef> written = new ArrayList<>();
      written.add(workspace.replaceAtomic(BUGS_FILE, pretty(document)));
      written.add(workspace.replaceAtomic("bugs/" + draft.bugId() + ".md",
         draft.markdown().getBytes(StandardCharsets.UTF_8)));
      return List.copyOf(written);
   }

   public static String redact(String value) {
      if (value == null || value.isBlank()) {
         return value == null ? "" : value;
      }
      Matcher matcher = SECRET_REFERENCE.matcher(value);
      StringBuilder redacted = new StringBuilder(value.length());
      int last = 0;
      while (matcher.find()) {
         redacted.append(redactSegment(value.substring(last, matcher.start())));
         redacted.append(matcher.group());
         last = matcher.end();
      }
      redacted.append(redactSegment(value.substring(last)));
      return redacted.toString();
   }

   private static String redactSegment(String value) {
      String masked = SECRETS.apply(value);
      return ASSIGNED_SECRET.matcher(masked).replaceAll("$1‹masked›");
   }

   private static List<String> redactAll(List<String> values) {
      List<String> redacted = new ArrayList<>();
      for (String value : values) {
         redacted.add(redact(value));
      }
      return redacted;
   }

   private static List<BugEvidence.Evidence> redactEvidence(
      List<BugEvidence.Evidence> values) {
      List<BugEvidence.Evidence> redacted = new ArrayList<>();
      for (BugEvidence.Evidence value : values) {
         redacted.add(new BugEvidence.Evidence(redact(value.evidenceId()), redact(value.type()),
            redact(value.origin()), redact(value.runId()), redact(value.relativePath()),
            redact(value.sha256()), redact(value.mediaType()), redact(value.description())));
      }
      return redacted;
   }

   private static BugEvidence.AuxiliaryView redactAuxiliary(
      BugEvidence.AuxiliaryView value) {
      Map<String, String> scope = new LinkedHashMap<>();
      value.regressionScope().forEach((key, item) -> scope.put(redact(key), redact(item)));
      return new BugEvidence.AuxiliaryView(redact(value.inputSummary()),
         redact(value.phenomenon()), redactAll(value.impactedModules()),
         redactAll(value.logTroubleshooting()), redactAll(value.sqlTroubleshooting()),
         redactAll(value.historicalBugs()), scope, redact(value.riskLevel()),
         redactAll(value.hypotheses()), redactAll(value.manualReviewChecklist()));
   }

   private static String automationReference(BugEvidence evidence) {
      return evidence.automationReference().isBlank()
         ? evidence.manifest().scriptRef() : evidence.automationReference();
   }

   private static List<String> reproductionSteps(String steps) {
      List<String> values = new ArrayList<>();
      for (String line : text(steps).split("\\R")) {
         if (!line.isBlank()) {
            values.add(line.trim());
         }
      }
      return List.copyOf(values);
   }

   /**
    * Fingerprint = case + stable scenario + stable assertion + normalized failure signature. It is
    * stable across repeated runs and does not deduplicate by title similarity.
    */
   static String fingerprint(BugEvidence evidence,
                             RunEvidence.AssertionOutcome outcome) {
      String signature = evidence.approvedCase().caseId() + "\n"
         + outcome.scenarioStableId() + "\n" + outcome.assertionId() + "\n"
         + normalize(outcome.failedStep() + "|" + outcome.expected() + "|" + outcome.actual());
      return io.karatelabs.ext.common.Sha256.a(signature.getBytes(StandardCharsets.UTF_8));
   }

   static String normalize(String value) {
      String lower = value == null ? "" : value.toLowerCase(Locale.ROOT);
      lower = lower.replaceAll("\\s+", " ").trim();
      lower = lower.replaceAll("\\b[0-9a-f]{8,}\\b", "<hex>");
      return lower.replaceAll("\\b\\d+\\b", "#");
   }

   private static List<Map<String, Object>> loadBugs(Workspace workspace) {
      java.nio.file.Path path = workspace.resolve(BUGS_FILE);
      if (!java.nio.file.Files.isRegularFile(path)) {
         return new ArrayList<>();
      }
      Object parsed;
      try {
         parsed = Json.parseStrict(java.nio.file.Files.readString(path,
            StandardCharsets.UTF_8));
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException("cannot read Bug drafts", e);
      }
      if (!(parsed instanceof Map<?, ?> document)) {
         throw new IllegalStateException("Bug drafts are not a JSON object: " + path);
      }
      if (!BUGS_SCHEMA.equals(string(document.get("schema")))) {
         throw new IllegalStateException("Bug draft schema is not " + BUGS_SCHEMA);
      }
      List<Map<String, Object>> bugs = new ArrayList<>();
      if (document.get("bugs") instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?> map) {
               Map<String, Object> value = new LinkedHashMap<>();
               map.forEach((key, item) -> value.put(String.valueOf(key), item));
               bugs.add(value);
            }
         }
      }
      return bugs;
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static List<String> history(Object first, Object second) {
      Set<String> values = new LinkedHashSet<>();
      for (Object source : List.of(first, second)) {
         if (source instanceof List<?> list) {
            for (Object element : list) {
               if (element instanceof String text && !text.isBlank()) {
                  values.add(text);
               }
            }
         }
      }
      return List.copyOf(values);
   }

   private static String earliest(String first, String second) {
      if (first.isBlank()) {
         return second;
      }
      if (second.isBlank()) {
         return first;
      }
      return first.compareTo(second) <= 0 ? first : second;
   }

   private static String latest(String first, String second) {
      if (first.isBlank()) {
         return second;
      }
      if (second.isBlank()) {
         return first;
      }
      return first.compareTo(second) >= 0 ? first : second;
   }

   private static String join(String... values) {
      List<String> parts = new ArrayList<>();
      for (String value : values) {
         if (value != null && !value.isBlank()) {
            parts.add(value.trim());
         }
      }
      return String.join(" | ", parts);
   }

   private static String string(Object value) {
      return value instanceof String text ? text : "";
   }

   private static String text(String value) {
      return value == null ? "" : value;
   }
}
