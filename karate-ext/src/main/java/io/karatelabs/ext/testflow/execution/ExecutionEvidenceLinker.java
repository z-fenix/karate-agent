package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Links one formal {@link RunRecord} to its persisted {@link RunEvidence} under a separate
 * {@code execution/formal/} history document.
 *
 * <p>Authoring, dry-run and diagnosis evidence is never written here. The linker rechecks the
 * evidence identity (run id, settled/terminal state, exact source and approved-case digests) and
 * only reports {@code observed=true} when the evidence is a real settled formal run with explicit
 * target/provider/navigation proof. Missing, mismatched or unsupported observations are recorded
 * as issues and can never be promoted into business proof.</p>
 */
public final class ExecutionEvidenceLinker {

   public static final String SCHEMA = "karate-test-flow-formal-evidence-link/v1";
   public static final String DIRECTORY = "execution/formal";

   private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");

   /**
    * Links and persists the run. The returned {@link Linked} is the only formal evidence history
    * entry the batch should carry.
    */
   public Linked link(Workspace workspace, String caseId, RunRecord record, RunEvidence evidence,
                      String expectedApprovedCaseDigest, String expectedSourceDigest) {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(record, "record");
      Objects.requireNonNull(evidence, "evidence");
      if (caseId == null || caseId.isBlank()) {
         throw new IllegalArgumentException("caseId must not be blank");
      }
      List<String> issues = new ArrayList<>();
      if (RunEvidence.STATUS_EMPTY.equals(evidence.terminalStatus())
         && evidence.runId().isBlank()) {
         issues.add("evidence.empty");
      }
      if (evidence.runId().isBlank()) {
         issues.add("evidence.runId.missing");
      } else if (!evidence.runId().equals(record.runId())) {
         issues.add("evidence.runId");
      }
      if (evidence.settled() != record.settled()) {
         issues.add("evidence.settled");
      }
      if (!evidence.terminalStatus().isBlank()
         && !evidence.terminalStatus().equals(record.terminalStatus())) {
         issues.add("evidence.terminalStatus");
      }
      if (expectedSourceDigest.isBlank()) {
         issues.add("expected.sourceDigest.missing");
      } else {
         if (!expectedSourceDigest.equals(record.sourceDigest())) {
            issues.add("record.sourceDigest");
         }
         if (!expectedSourceDigest.equals(evidence.sourceDigest())) {
            issues.add("evidence.sourceDigest");
         }
      }
      if (expectedApprovedCaseDigest.isBlank()) {
         issues.add("expected.approvedCase.missing");
      } else if (!expectedApprovedCaseDigest.equals(evidence.approvedCaseDigest())) {
         issues.add("evidence.approvedCase");
      }
      if (!RunEvidence.ORIGIN_FORMAL.equals(evidence.origin())) {
         issues.add("evidence.origin:" + evidence.origin());
      }
      boolean sourceBound = !expectedSourceDigest.isBlank()
         && expectedSourceDigest.equals(record.sourceDigest())
         && expectedSourceDigest.equals(evidence.sourceDigest());
      boolean caseBound = !expectedApprovedCaseDigest.isBlank()
         && expectedApprovedCaseDigest.equals(evidence.approvedCaseDigest());
      boolean observed = issues.isEmpty()
         && sourceBound
         && caseBound
         && RunEvidence.ORIGIN_FORMAL.equals(evidence.origin())
         && evidence.realRun()
         && !evidence.modelInvoked()
         && !evidence.target().environment().isBlank()
         && !evidence.target().provider().isBlank()
         && evidence.target().navigationReached()
         && !evidence.target().url().isBlank()
         && evidence.target().url().equals(evidence.target().reachedUrl());
      if (!observed && issues.isEmpty()) {
         issues.add("observation.unsupported");
      }

      String evidenceRef = "";
      if (RUN_ID.matcher(record.runId()).matches() && !record.runId().contains("..")) {
         evidenceRef = DIRECTORY + "/" + record.runId() + ".json";
         workspace.replaceAtomic(evidenceRef, bytes(linkDocument(caseId, record, evidence,
            expectedApprovedCaseDigest, expectedSourceDigest, observed, issues)));
      }
      return new Linked(observed, evidenceRef, record, evidence, List.copyOf(issues));
   }

   private static Map<String, Object> linkDocument(String caseId, RunRecord record,
                                                    RunEvidence evidence,
                                                    String expectedApprovedCaseDigest,
                                                    String expectedSourceDigest,
                                                    boolean observed,
                                                    List<String> issues) {
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("schema", SCHEMA);
      document.put("caseId", caseId);
      document.put("runId", record.runId());
      document.put("runType", record.runType());
      document.put("origin", evidence.origin());
      document.put("observed", observed);
      document.put("settled", record.settled());
      document.put("terminalStatus", record.terminalStatus());
      document.put("sourceDigest", record.sourceDigest());
      document.put("approvedCaseDigest", expectedApprovedCaseDigest);
      document.put("evidenceApprovedCaseDigest", evidence.approvedCaseDigest());
      document.put("evidenceSourceDigest", evidence.sourceDigest());
      document.put("expectedSourceDigest", expectedSourceDigest);
      document.put("dryRun", record.dryRun());
      document.put("modelInvoked", evidence.modelInvoked());
      document.put("simulated", evidence.simulated());
      Map<String, Object> target = new LinkedHashMap<>();
      target.put("environment", evidence.target().environment());
      target.put("provider", evidence.target().provider());
      target.put("url", evidence.target().url());
      target.put("navigationReached", evidence.target().navigationReached());
      target.put("reachedUrl", evidence.target().reachedUrl());
      document.put("target", target);
      Map<String, Object> configuration = new LinkedHashMap<>();
      configuration.put("browser", record.browser());
      configuration.put("protocol", record.protocol());
      configuration.put("configVersion", record.configVersion());
      configuration.put("environment", record.environment());
      configuration.put("provider", record.provider());
      configuration.put("target", record.target());
      configuration.put("mockPolicy", record.mockPolicy());
      document.put("configuration", configuration);
      Object recordedAt = record.attributes().get("recordedAt");
      document.put("recordedAt", recordedAt instanceof String text && !text.isBlank()
         ? text : java.time.Instant.now().toString());
      document.put("evidenceRef", "runs/" + record.runId()
         + "/testflow-run-evidence.json");
      List<Map<String, Object>> artifacts = new ArrayList<>();
      for (ArtifactRef artifact : record.artifacts()) {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("path", artifact.path());
         value.put("sha256", artifact.sha256());
         value.put("size", artifact.size());
         artifacts.add(value);
      }
      document.put("artifacts", artifacts);
      document.put("issues", issues);
      return document;
   }

   private static byte[] bytes(Map<String, Object> document) {
      return (Json.of(document).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   /** One verified formal evidence link. */
   public record Linked(
      boolean observed,
      String evidenceRef,
      RunRecord record,
      RunEvidence evidence,
      List<String> issues
   ) {

      public Linked {
         evidenceRef = evidenceRef == null ? "" : evidenceRef;
         record = Objects.requireNonNull(record, "record");
         evidence = Objects.requireNonNull(evidence, "evidence");
         issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
      }
   }
}
