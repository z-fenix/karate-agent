package io.karatelabs.ext.max;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.analysis.AnalysisFixtures;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.prompt.PromptFixtures;
import io.karatelabs.ext.testflow.analysis.prompt.PromptTestRequest;
import io.karatelabs.ext.testflow.analysis.regression.RegressionFixtures;
import io.karatelabs.ext.testflow.analysis.regression.RegressionWorkflow;
import io.karatelabs.ext.testflow.clarification.ClarificationFixtures;
import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.TestFlowStateMachine;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.e2e.AcceptanceSupport;
import io.karatelabs.ext.testflow.stage.StageContext;
import io.karatelabs.ext.testflow.stage.StageResult;
import io.karatelabs.ext.testflow.stage.TestFlowStageExecutor;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * CLI adapter contract for {@code karate test-flow}.
 *
 * <p>The command binds explicit external values (actor, origin, digest, acceptances) into the
 * shared {@link TestFlowService}, returns distinct exit codes for blocked flows and stale
 * approvals, and prints redacted structured errors.</p>
 */
public class TestFlowCommandTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path root;
   private ByteArrayOutputStream out;
   private ByteArrayOutputStream err;

   @Before
   public void setUp() throws Exception {
      root = temp.newFolder("project").toPath();
      out = new ByteArrayOutputStream();
      err = new ByteArrayOutputStream();
   }

   @Test
   public void controlJsonRejectsParentTraversalBeforeWorkflowMutation() throws Exception {
      rejectedControlJson("parent");
   }

   @Test
   public void controlJsonRejectsExternalAbsolutePathsBeforeWorkflowMutation() throws Exception {
      rejectedControlJson("absolute");
   }

   @Test
   public void controlJsonRejectsFileSymlinksBeforeWorkflowMutation() throws Exception {
      rejectedControlJson("symlink");
   }

   @Test
   public void controlJsonRejectsSymlinkAncestorsBeforeWorkflowMutation() throws Exception {
      rejectedControlJson("ancestor");
   }

   @Test
   public void controlJsonRejectsNonRegularInputsBeforeWorkflowMutation() throws Exception {
      rejectedControlJson("directory");
   }

   @Test
   public void controlJsonRejectsOverCeilingBeforeParsingOrWorkflowMutation() throws Exception {
      rejectedControlJson("oversize");
   }

   @Test
   public void controlJsonSyntaxErrorsNeverEchoUntrustedContent() throws Exception {
      rejectedControlJson("malformed");
   }

   @Test
   public void invalidPromptControlIsRejectedBeforeStatusCanInvalidateApprovals() throws Exception {
      for (String flag : List.of("--prompt-r-scope-file", "--prompt-t-scope-file")) {
         root = temp.newFolder("stale-" + flag.substring(2)).toPath();
         clear();
         DesignFixtures.installCaseReviewWithPromptScope(root,
            io.karatelabs.ext.testflow.analysis.prompt.PromptScopeParser
               .parseRequirementScope(promptRequirementScopeMap()));
         TestFlowService service = new TestFlowService(root);
         service.approvals().approveCases("flow-1", ApprovalFixtures.validT(promptTestScope()));
         ApprovalFixtures.changeAcceptedRequirementText();
         Map<String, String> before = workflowFileDigests();
         Path external = writeJson(temp.getRoot().toPath().resolve(flag.substring(2) + ".json"),
            flag.contains("-r-") ? promptRequirementScopeMap() : promptTestScopeMap());
         TestFlowCommand command = command(service, "approve");
         int exit = new picocli.CommandLine(command).execute("approve", "flow-1",
            "--root", root.toString(), flag, external.toString());
         assertEquals(err.toString(), TestFlowCommand.EXIT_USAGE, exit);
         assertTrue(err.toString(), String.valueOf(json(err).get("error")).contains("designated root"));
         assertEquals("invalid file must not trigger approval reconciliation", before, workflowFileDigests());
      }
   }

   /** All three reader families, including both R/T flags at status and approval boundaries. */
   private void rejectedControlJson(String kind) throws Exception {
      List<Throwable> failures = new ArrayList<>();
      for (String binding : List.of("analysis", "revision", "r-status", "r-approve",
            "t-status", "t-approve")) {
         root = temp.newFolder("control-" + kind + "-" + binding).toPath();
         clear();
         var modelCalls = new java.util.concurrent.atomic.AtomicInteger();
         TestFlowService service = new TestFlowService(root, (TestFlowStageExecutor) context -> {
            modelCalls.incrementAndGet();
            throw new AssertionError("control JSON must not dispatch a stage");
         });
         TestFlowCommand command;
         Path valid;
         String flag;
         if (binding.equals("analysis")) {
            command = command(service, "analyze");
            command.flowId = "control-analysis";
            command.workflowKind = "sql";
            command.triggerOrigin = "user_supplied";
            valid = Path.of(writeAnalysisInput());
            flag = "--input-file";
         } else if (binding.equals("revision")) {
            DesignFixtures.installCaseReviewForReview(root);
            command = command(service, "revise");
            command.actor = "tester";
            command.origin = "cli";
            command.digest = service.status("flow-1").canonicalCasesDigest();
            valid = revisionFile();
            flag = "--revision-file";
         } else if (binding.startsWith("r-")) {
            ApprovalFixtures.install(root);
            var request = ApprovalFixtures.validRWithDesignEvidenceAndPromptScope(
               DesignFixtures.generalDesignEvidence(),
               io.karatelabs.ext.testflow.analysis.prompt.PromptScopeParser
                  .parseRequirementScope(promptRequirementScopeMap()));
            command = command(service, binding.endsWith("status") ? "status" : "approve");
            command.actor = request.actor();
            command.origin = request.origin();
            command.digest = request.expectedDigest();
            command.acceptedRiskIds = request.acceptedRiskIds();
            command.acceptedExclusionIds = request.acceptedExclusionIds();
            valid = writeJson(root.resolve("control-r.json"), promptRequirementScopeMap());
            flag = "--prompt-r-scope-file";
         } else {
            DesignFixtures.installCaseReviewWithPromptScope(root,
               io.karatelabs.ext.testflow.analysis.prompt.PromptScopeParser
                  .parseRequirementScope(promptRequirementScopeMap()));
            var request = ApprovalFixtures.validT(promptTestScope());
            command = command(service, binding.endsWith("status") ? "status" : "approve");
            command.actor = request.actor();
            command.origin = request.origin();
            command.digest = request.expectedDigest();
            command.selectedCaseIds = request.selectedCaseIds();
            command.acceptedAuditFindingIds = request.acceptedAuditFindingIds();
            command.acceptedCandidateCaseIds = request.acceptedCandidateCaseIds();
            applyPolicy(command, request.executionPolicy());
            valid = writeJson(root.resolve("control-t.json"), promptTestScopeMap());
            flag = "--prompt-t-scope-file";
         }
         Path input;
         String argument;
         String expected;
         if (kind.equals("parent") || kind.equals("absolute")) {
            input = temp.getRoot().toPath().resolve("outside-" + kind + "-" + binding + ".json");
            Files.copy(valid, input);
            argument = kind.equals("absolute") ? input.toString() : "../" + input.getFileName();
            expected = "designated root";
         } else if (kind.equals("symlink")) {
            input = root.resolve("control-alias.json");
            Files.createSymbolicLink(input, valid.getFileName());
            argument = input.toString();
            expected = "symbolic-link";
         } else if (kind.equals("ancestor")) {
            Path directory = root.resolve("real-controls");
            Files.createDirectory(directory);
            Files.copy(valid, directory.resolve("input.json"));
            Files.createSymbolicLink(root.resolve("aliased-controls"), directory.getFileName());
            argument = "aliased-controls/input.json";
            expected = "symbolic-link";
         } else if (kind.equals("directory")) {
            input = Files.createDirectory(root.resolve("control-directory"));
            argument = input.toString();
            expected = "regular file";
         } else if (kind.equals("oversize")) {
            input = root.resolve("over-ceiling.json");
            long ceiling = io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes();
            try (var file = java.nio.channels.FileChannel.open(input,
                  java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)) {
               file.position(ceiling);
               file.write(java.nio.ByteBuffer.wrap(new byte[]{' '}));
            }
            assertEquals(ceiling + 1, Files.size(input)); // Sparse fixture, not a giant in-memory string.
            argument = input.toString();
            expected = "byte limit";
         } else {
            input = root.resolve("malformed-control.json");
            Files.writeString(input, "{\"CONTROL_JSON_INERT_SENTINEL\":");
            argument = input.toString();
            expected = "valid JSON object";
         }
         Map<String, String> before = workflowFileDigests();
         int exit = new picocli.CommandLine(command).execute(command.operation,
            command.flowId, "--root", root.toString(), flag, argument);
         // Accumulate assertions so every reader/gate is exercised even on a genuine RED run.
         try {
            assertEquals(binding + " " + kind + " output=" + err, TestFlowCommand.EXIT_USAGE, exit);
            assertEquals("BAD_REQUEST", json(err).get("code"));
            assertTrue(binding + ": " + err, String.valueOf(json(err).get("error")).contains(expected));
            assertFalse(err.toString(StandardCharsets.UTF_8).contains("CONTROL_JSON_INERT_SENTINEL"));
            assertEquals(binding + " mutated workflow bytes", before, workflowFileDigests());
            assertEquals(0, modelCalls.get());
         } catch (AssertionError failure) { failures.add(failure); }
      }
      org.junit.runners.model.MultipleFailureException.assertEmpty(failures);
   }

   private Map<String, String> workflowFileDigests() throws IOException {
      Map<String, String> files = new LinkedHashMap<>();
      Path flows = root.resolve("test-flows");
      if (Files.isDirectory(flows)) try (var paths = Files.walk(flows)) {
         for (Path path : paths.filter(Files::isRegularFile).sorted().toList())
            files.put(flows.relativize(path).toString(), Sha256.a(Files.readAllBytes(path)));
      }
      return files;
   }

   @Test
   public void configuredCatalogMasksOrdinaryCliErrors() throws Exception {
      String generated = java.util.UUID.randomUUID().toString();
      var catalog = new io.karatelabs.ext.agent.llm.SecretRedactor(() -> Map.of("LOCAL_TEST_CREDENTIAL", generated));
      TestFlowCommand command = new TestFlowCommand(catalog);
      command.root = root.toString();
      command.out = new PrintStream(out, true, StandardCharsets.UTF_8);
      command.err = new PrintStream(err, true, StandardCharsets.UTF_8);
      command.env = name -> null;
      command.operation = "ordinary-" + generated;
      assertEquals(TestFlowCommand.EXIT_USAGE, command.run());
      assertFalse("configured value leaked in CLI error", err.toString(StandardCharsets.UTF_8).contains(generated));
   }

   @Test
   public void configuredCliMaskStillAppliesToTheBundledNativeResource() throws Exception {
      Workspace workspace = AcceptanceSupport.completedApiFlowForExport();
      TestFlowCommand command = new TestFlowCommand(text -> text.replace("Prism", "‹masked›"));
      command.operation = "export";
      command.root = workspace.projectRoot().toString();
      command.flowId = workspace.flowId();
      command.outputDir = "restricted-export";
      command.out = new PrintStream(out, true, StandardCharsets.UTF_8);
      command.env = name -> null;
      assertEquals(TestFlowCommand.EXIT_BLOCKED, command.run());
      var response = json(out);
      assertEquals("INCOMPLETE", response.get("testVerdict"));
      assertTrue(((List<?>) response.get("integrityIssues")).stream()
         .anyMatch(issue -> issue.toString().startsWith("native.karate.artifact.secret:")));
      try (var files = Files.walk(workspace.resolve("restricted-export/karate/native"))) {
         assertFalse(files.anyMatch(path -> path.endsWith("res/prism.min.js")));
      }
   }

   @Test
   public void cliStillMasksGenericSecretsInStoredBlockers() throws Exception {
      ApprovalFixtures.install(root);
      new FlowStore(ApprovalFixtures.workspace()).update(snapshot -> {
         var data = new LinkedHashMap<>(snapshot.data());
         data.put("blockers", List.of("request failed with api_key=EXAMPLEVALUE12345"));
         return snapshot.withState(TestFlowState.BLOCKED).withData(data);
      });
      TestFlowCommand command = new TestFlowCommand();
      command.operation = "status";
      command.root = root.toString();
      command.flowId = "flow-1";
      command.out = new PrintStream(out, true, StandardCharsets.UTF_8);
      command.env = name -> null;
      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      var status = json(out);
      assertEquals("BLOCKED", status.get("state"));
      var blockers = (List<?>) status.get("blockers");
      assertTrue(blockers.contains("request failed with api_key=‹masked›"));
      assertFalse(blockers.stream().anyMatch(value -> value.toString().contains("EXAMPLEVALUE12345")));
   }

   @Test
   public void statusUsesTheDefaultProductionWiringWithoutRequiringAnApiKey() throws Exception {
      ApprovalFixtures.install(root);
      TestFlowCommand command = new TestFlowCommand();
      command.root = root.toString();
      command.out = new PrintStream(out, true, StandardCharsets.UTF_8);
      command.err = new PrintStream(err, true, StandardCharsets.UTF_8);
      command.env = name -> null; // read-only status never builds the lazy stage client
      command.operation = "status";
      command.flowId = "flow-1";

      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      assertEquals("AWAITING_REQUIREMENTS_APPROVAL", json(out).get("state"));
   }

   @Test
   public void statusUsesTheSharedServiceAndReturnsZero() throws Exception {
      ApprovalFixtures.install(root);
      TestFlowService service = TestFlowService.at(root);
      TestFlowCommand command = command(service);
      command.operation = "status";
      command.flowId = "flow-1";

      assertEquals(TestFlowCommand.EXIT_OK, command.run());

      Map<String, Object> status = json(out);
      assertEquals("AWAITING_REQUIREMENTS_APPROVAL", status.get("state"));
      assertEquals(service.status("flow-1").requirementsDigest(),
         status.get("requirementsDigest"));
   }

   @Test
   public void blockedFlowReturnsTheBlockedExitCode() throws Exception {
      writeDocument();
      ScriptedStageExecutor executor = new ScriptedStageExecutor(validReport());
      executor.failNext();
      TestFlowCommand command = command(new TestFlowService(root, executor));
      command.operation = "start";
      command.flowId = "flow-1";
      command.documents = List.of("docs/prd.md");

      assertEquals(TestFlowCommand.EXIT_BLOCKED, command.run());

      Map<String, Object> status = json(out);
      assertEquals("BLOCKED", status.get("state"));
      Map<String, Object> flow = asMap(Json.parseStrict(Files.readString(
         Workspace.open(root, "flow-1").resolve("flow.json"))));
      assertEquals(List.of("scripted clarification failure"),
         asMap(flow.get("data")).get("blockers"));
   }

   @Test
   public void staleApprovalReturnsTheApprovalRequiredExitCodeAndWritesNothing()
      throws Exception {
      ApprovalFixtures.install(root);
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "approve";
      command.flowId = "flow-1";
      command.actor = "tester";
      command.origin = "cli";
      command.digest = "0".repeat(64);

      assertEquals(TestFlowCommand.EXIT_APPROVAL_REQUIRED, command.run());

      Map<String, Object> error = json(err);
      assertEquals("APPROVAL_REQUIRED", error.get("code"));
      assertTrue(String.valueOf(error.get("error")).contains("stale"));
      assertEquals(0, approvalFileCount());
   }

   @Test
   public void approveBindsExplicitAuthorityAndResumeAdvancesTheFlow() throws Exception {
      writeDocument();
      ScriptedStageExecutor executor = new ScriptedStageExecutor(validReport());
      TestFlowService service = new TestFlowService(root, executor);
      TestFlowCommand command = command(service);

      command.operation = "start";
      command.flowId = "flow-1";
      command.documents = List.of("docs/prd.md");
      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      assertEquals("AWAITING_REQUIREMENTS_APPROVAL", json(out).get("state"));
      clear();

      String digest = service.status("flow-1").requirementsDigest();
      command.operation = "approve";
      command.actor = "product-owner";
      command.origin = "cli";
      command.digest = digest;
      command.acceptedRiskIds = List.of("Q002");
      command.acceptedExclusionIds = List.of("N001");
      command.comments = "accepted remaining P1 risk and exclusion";
      assertEquals(TestFlowCommand.EXIT_OK, command.run());

      Map<String, Object> approved = json(out);
      Map<String, Object> approval = asMap(approved.get("approval"));
      assertEquals("product-owner", approval.get("actor"));
      assertEquals("cli", approval.get("origin"));
      assertEquals(digest, approval.get("digest"));
      assertNotNull(approval.get("approvedAt"));

      String approvalId = (String) approval.get("approvalId");
      Map<String, Object> record = record(approvalId);
      assertEquals("product-owner", record.get("actor"));
      assertEquals("cli", record.get("origin"));
      assertEquals(digest, record.get("digest"));
      assertEquals(List.of("Q002"), record.get("acceptedRiskIds"));
      assertEquals(List.of("N001"), record.get("acceptedExclusionIds"));

      clear();
      command.operation = "resume";
      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      assertEquals("DESIGNING", json(out).get("state"));
   }

   @Test
   public void exportReachesTheReadOnlyServiceAndFailsClosedWithoutAnApprovedSelection()
      throws Exception {
      ApprovalFixtures.install(root);
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "export";
      command.flowId = "flow-1";
      command.outputDir = "reports";

      assertEquals(TestFlowCommand.EXIT_APPROVAL_REQUIRED, command.run());
      assertEquals("APPROVAL_REQUIRED", json(err).get("code"));
      assertFalse(Files.exists(Workspace.open(root, "flow-1")
         .resolve("reports/test-report.json")));
   }

   @Test
   public void approveWithoutExplicitExternalAuthorityIsAUsageError() throws Exception {
      ApprovalFixtures.install(root);
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "approve";
      command.flowId = "flow-1";
      command.origin = "cli";
      command.digest = TestFlowService.at(root).status("flow-1").requirementsDigest();

      assertEquals(TestFlowCommand.EXIT_USAGE, command.run());
      assertEquals("BAD_REQUEST", json(err).get("code"));
      assertEquals(0, approvalFileCount());
   }

   @Test
   public void statusWithTSelectionReturnsTheProposalDigestAndPlainStatusStaysCompatible()
      throws Exception {
      DesignFixtures.installCaseReview(root);
      io.karatelabs.ext.testflow.core.CaseApprovalRequest valid = ApprovalFixtures.validT();
      TestFlowCommand command = command(TestFlowService.at(root));

      command.operation = "status";
      command.flowId = "flow-1";
      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      Map<String, Object> plain = json(out);
      assertEquals(null, plain.get("casesDigest"));
      clear();

      command.selectedCaseIds = valid.selectedCaseIds();
      command.targetEnvironment = valid.executionPolicy().targetEnvironment();
      command.allowedHosts = valid.executionPolicy().allowedHosts();
      command.protocols = valid.executionPolicy().protocols();
      command.accountRoles = valid.executionPolicy().accountRoles();
      command.secretReferences = valid.executionPolicy().secretReferences();
      command.mockPolicy = valid.executionPolicy().mockPolicy();
      command.maxRetries = valid.executionPolicy().maxRetries();
      command.maxRepairs = valid.executionPolicy().maxRepairs();
      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      assertNotNull(json(out).get("casesDigest"));
   }

   @Test
   public void approveDispatchesToTWithTheExactSelectionAndPolicy() throws Exception {
      DesignFixtures.installCaseReview(root);
      io.karatelabs.ext.testflow.core.CaseApprovalRequest valid = ApprovalFixtures.validT();
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "approve";
      command.flowId = "flow-1";
      command.actor = valid.actor();
      command.origin = valid.origin();
      command.digest = valid.expectedDigest();
      command.acceptedAuditFindingIds = valid.acceptedAuditFindingIds();
      command.acceptedCandidateCaseIds = valid.acceptedCandidateCaseIds();
      command.selectedCaseIds = valid.selectedCaseIds();
      command.targetEnvironment = valid.executionPolicy().targetEnvironment();
      command.allowedHosts = valid.executionPolicy().allowedHosts();
      command.protocols = valid.executionPolicy().protocols();
      command.accountRoles = valid.executionPolicy().accountRoles();
      command.secretReferences = valid.executionPolicy().secretReferences();
      command.mockPolicy = valid.executionPolicy().mockPolicy();
      command.maxRetries = valid.executionPolicy().maxRetries();
      command.maxRepairs = valid.executionPolicy().maxRepairs();

      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      Map<String, Object> approval = asMap(json(out).get("approval"));
      assertEquals("cases", approval.get("kind"));
      Map<String, Object> record = caseRecord((String) approval.get("approvalId"));
      assertEquals(valid.selectedCaseIds(), record.get("selectedCaseIds"));
      assertEquals(valid.executionPolicy().targetEnvironment(),
         asMap(record.get("executionPolicy")).get("targetEnvironment"));
   }

   @Test
   public void reviseReachesTheSameServiceAndRejectsStageOrigins() throws Exception {
      DesignFixtures.installCaseReviewForReview(root);
      TestFlowCommand command = command(TestFlowService.at(root));
      Path revisionFile = revisionFile();
      command.operation = "status";
      command.flowId = "flow-1";
      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      String canonicalDigest = (String) json(out).get("canonicalCasesDigest");
      assertNotNull("the external CLI status must expose the canonical cases digest",
         canonicalDigest);
      clear();

      command.operation = "revise";
      command.actor = "tester";
      command.origin = "cli";
      command.digest = canonicalDigest;
      command.reason = "rename through CLI";
      command.revisionFile = root.relativize(revisionFile).toString();

      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      assertEquals("AUDITING", asMap(json(out).get("status")).get("state"));
      Map<String, Object> revisions = asMap(Json.parseStrict(Files.readString(
         DesignFixtures.workspace().resolve("design/case-revisions.json"))));
      assertEquals("tester", revisions.get("actor"));
      assertEquals("cli", revisions.get("origin"));
      assertNotNull(revisions.get("canonicalDigest"));

      clear();
      command.actor = "stage";
      command.origin = "stage";
      assertEquals(TestFlowCommand.EXIT_APPROVAL_REQUIRED, command.run());
      assertEquals("APPROVAL_REQUIRED", json(err).get("code"));
   }

   @Test
   public void incompleteTProposalIsAUsageErrorInsteadOfASilentNullDigest() throws Exception {
      DesignFixtures.installCaseReview(root);
      io.karatelabs.ext.testflow.core.CaseApprovalRequest valid = ApprovalFixtures.validT();
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "status";
      command.flowId = "flow-1";
      command.selectedCaseIds = valid.selectedCaseIds();
      // No target environment / hosts / protocols / mock policy: the T proposal is incomplete.

      assertEquals(TestFlowCommand.EXIT_USAGE, command.run());
      assertEquals("BAD_REQUEST", json(err).get("code"));
      assertTrue(String.valueOf(json(err).get("error")).contains("T proposal"));
   }

   private Path revisionFile() throws Exception {
      Map<String, Object> canonical = DesignFixtures.readJson("design/canonical-cases.json");
      Map<String, Object> original = null;
      for (Object element : (List<?>) canonical.get("cases")) {
         @SuppressWarnings("unchecked")
         Map<String, Object> value = (Map<String, Object>) element;
         if ("TC-FORMAL-001".equals(value.get("caseId"))) {
            original = value;
         }
      }
      assertNotNull(original);
      Map<String, Object> replacement = new LinkedHashMap<>(original);
      replacement.put("caseId", "TC-FORMAL-003");
      Map<String, Object> revision = new LinkedHashMap<>();
      revision.put("oldCaseId", "TC-FORMAL-001");
      revision.put("newCaseId", "TC-FORMAL-003");
      revision.put("changeReason", "rename through CLI");
      revision.put("replacement", replacement);
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("revisions", List.of(revision));
      Path file = root.resolve("revision.json");
      Files.writeString(file, Json.of(document).toStringPretty(), StandardCharsets.UTF_8);
      return file;
   }

   @Test
   public void tApprovalRejectsStaleDigestAndInternalOriginWithoutWriting() throws Exception {
      DesignFixtures.installCaseReview(root);
      io.karatelabs.ext.testflow.core.CaseApprovalRequest valid = ApprovalFixtures.validT();
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "approve";
      command.flowId = "flow-1";
      command.actor = valid.actor();
      command.origin = valid.origin();
      command.digest = valid.expectedDigest();
      command.acceptedAuditFindingIds = valid.acceptedAuditFindingIds();
      command.acceptedCandidateCaseIds = valid.acceptedCandidateCaseIds();
      command.selectedCaseIds = valid.selectedCaseIds();
      command.targetEnvironment = valid.executionPolicy().targetEnvironment();
      command.allowedHosts = valid.executionPolicy().allowedHosts();
      command.protocols = valid.executionPolicy().protocols();
      command.accountRoles = valid.executionPolicy().accountRoles();
      command.secretReferences = valid.executionPolicy().secretReferences();
      command.mockPolicy = valid.executionPolicy().mockPolicy();
      command.maxRetries = valid.executionPolicy().maxRetries();
      command.maxRepairs = valid.executionPolicy().maxRepairs();

      DesignFixtures.changeCandidateGap("TC-CAND-001", "changed after review");
      assertEquals(TestFlowCommand.EXIT_APPROVAL_REQUIRED, command.run());
      assertEquals("APPROVAL_REQUIRED", json(err).get("code"));
      assertEquals(0, caseApprovalFileCount());

      DesignFixtures.changeCandidateGap("TC-CAND-001", "等待产品确认金额阈值");
      clear();
      command.actor = "stage";
      command.origin = "stage";
      assertEquals(TestFlowCommand.EXIT_APPROVAL_REQUIRED, command.run());
      assertEquals(0, caseApprovalFileCount());
   }

   private long caseApprovalFileCount() {
      Path directory = root.resolve("test-flows/flow-1/approvals");
      if (!Files.isDirectory(directory)) {
         return 0;
      }
      try (var stream = Files.list(directory)) {
         return stream.filter(Files::isRegularFile)
            .filter(path -> path.getFileName().toString().startsWith("cases-"))
            .count();
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   @Test
   public void errorsAreRedacted() throws Exception {
      ApprovalFixtures.install(root);
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "status";
      command.flowId = "bad token=supersecretvalue";

      assertEquals(TestFlowCommand.EXIT_USAGE, command.run());

      String text = err.toString(StandardCharsets.UTF_8);
      assertFalse(text.contains("supersecretvalue"));
      assertTrue(text.contains("‹masked›"));
      assertEquals("BAD_REQUEST", json(err).get("code"));
   }

   @Test
   public void helpDocumentsTheClientConflictExitCode() {
      String description = String.join(" ",
         TestFlowCommand.class.getAnnotation(picocli.CommandLine.Command.class).description());
      assertTrue(description, description.contains("EXIT_CONFLICT"));
      assertTrue(description, description.contains("5 conflict"));
   }

   @Test
   public void linkAndImportRegressionReachTheSharedProductionPath() throws Exception {
      DesignFixtures.installCaseReview(root);
      AnalysisReport report = new RegressionWorkflow(root)
         .analyze(RegressionFixtures.repeatCallbackWithHistoricalP0("cli-regression"));
      TestFlowCommand command = command(TestFlowService.at(root));

      command.operation = "link-regression";
      command.flowId = "flow-1";
      command.analysisId = report.analysisId();
      command.expectedReportDigest = report.reportDigest();
      command.actor = "tester";
      command.origin = "cli";
      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      Map<String, Object> link = json(out);
      assertEquals(true, link.get("linked"));
      assertEquals(false, link.get("executed"));
      assertEquals(report.reportDigest(), link.get("reportDigest"));
      clear();

      command.operation = "import-regression";
      command.analysisId = report.analysisId();
      command.expectedReportDigest = report.reportDigest();
      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      Map<String, Object> imported = json(out);
      assertEquals("AUDITING", imported.get("state"));
      assertEquals(false, imported.get("executed"));
      assertEquals(true, imported.get("requiresAudit"));
      assertEquals(true, imported.get("requiresCaseApproval"));
      assertTrue(Files.isRegularFile(Workspace.open(root, "flow-1")
         .resolve("design/regression-scope.json")));
   }

   @Test
   public void linkRegressionRejectsAStaleDigestAndPreRFlow() throws Exception {
      DesignFixtures.installCaseReview(root);
      AnalysisReport report = new RegressionWorkflow(root)
         .analyze(RegressionFixtures.repeatCallbackWithHistoricalP0("cli-regression-negative"));
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "link-regression";
      command.flowId = "flow-1";
      command.analysisId = report.analysisId();
      command.expectedReportDigest = RegressionFixtures.ZERO_DIGEST;
      command.actor = "tester";
      command.origin = "cli";
      assertEquals(TestFlowCommand.EXIT_CONFLICT, command.run());
      assertEquals("ANALYSIS_REVIEW_STALE", json(err).get("code"));

      root = temp.newFolder("pre-r").toPath();
      out = new ByteArrayOutputStream();
      err = new ByteArrayOutputStream();
      ApprovalFixtures.install(root);
      command = command(TestFlowService.at(root));
      AnalysisReport preR = new RegressionWorkflow(root)
         .analyze(RegressionFixtures.repeatCallbackWithHistoricalP0("pre-r-regression"));
      command.operation = "link-regression";
      command.flowId = "flow-1";
      command.analysisId = preR.analysisId();
      command.expectedReportDigest = preR.reportDigest();
      command.actor = "tester";
      command.origin = "cli";
      int preRCode = command.run();
      assertEquals("pre-R link output=" + err.toString(StandardCharsets.UTF_8),
         TestFlowCommand.EXIT_APPROVAL_REQUIRED, preRCode);
      assertEquals("APPROVAL_REQUIRED", json(err).get("code"));
   }

   @Test
   public void analyzeAndReviewReturnTheCommonEnvelopeWithoutStageBindings() throws Exception {
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "analyze";
      command.flowId = "analysis-cli";
      command.workflowKind = "sql";
      command.triggerOrigin = "user_supplied";
      command.analysisInputFile = root.relativize(Path.of(writeAnalysisInput())).toString();

      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      Map<String, Object> analyzed = json(out);
      assertEquals("analysis-cli", analyzed.get("flowId"));
      assertEquals("sql", analyzed.get("workflow"));
      assertNull(analyzed.get("businessTestVerdict"));
      String analysisId = (String) analyzed.get("analysisId");
      String digest = (String) analyzed.get("reportDigest");
      assertNotNull(analysisId);
      assertNotNull(digest);

      clear();
      command.operation = "review";
      command.analysisId = analysisId;
      command.reviewer = "reviewer-1";
      command.expectedReportDigest = digest;
      command.comments = "Reviewed from the CLI.";

      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      Map<String, Object> review = json(out);
      assertEquals("reviewed", review.get("reviewStatus"));
      assertEquals(analysisId, review.get("analysisId"));
      assertEquals("Reviewed from the CLI.", review.get("comments"));
      assertEquals("cli", review.get("source"));
      assertEquals(false, ((Map<?, ?>) review.get("permissions")).get("canPublish"));
   }

   @Test
   public void analyzeBlockedUsesExitBlockedAndReportsExactFlowId() throws Exception {
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "analyze";
      command.workflowKind = "sql";
      command.triggerOrigin = "user_supplied";
      command.analysisInputFile = writeAnalysisInputWithoutEnvironment();

      command.flowId = "blocked-cli";
      assertEquals(TestFlowCommand.EXIT_BLOCKED, command.run());
      Map<String, Object> blocked = json(out);
      assertEquals(409, ((Number) blocked.get("status")).intValue());
      assertEquals("ANALYSIS_BLOCKED", blocked.get("code"));
      assertEquals("blocked-cli", blocked.get("flowId"));
      assertTrue(blocked.get("blockers").toString()
         .contains("analysis.environment.missing"));

      clear();
      assertEquals(TestFlowCommand.EXIT_BLOCKED, command.run());
      Map<String, Object> retry = json(out);
      assertEquals("ANALYSIS_BLOCKED", retry.get("code"));
      assertEquals("blocked-cli", retry.get("flowId"));

      clear();
      command.flowId = null;
      assertEquals(TestFlowCommand.EXIT_BLOCKED, command.run());
      Map<String, Object> generated = json(out);
      assertTrue(String.valueOf(generated.get("flowId")),
         String.valueOf(generated.get("flowId")).startsWith("analysis-"));
   }

   @Test
   public void existingMainFlowAnalysisIdIsRejectedWithoutSideEffects() throws Exception {
      ApprovalFixtures.install(root);
      Path flow = root.resolve("test-flows/flow-1");
      for (String relative : List.of("analyses", "reports")) {
         Path directory = flow.resolve(relative);
         if (Files.isDirectory(directory) && isEmptyDirectory(directory)) {
            Files.delete(directory);
         }
      }
      List<String> before = directoryNames(flow);
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "analyze";
      command.flowId = "flow-1";
      command.workflowKind = "sql";
      command.triggerOrigin = "user_supplied";
      command.analysisInputFile = writeAnalysisInput();

      assertEquals(TestFlowCommand.EXIT_USAGE, command.run());
      assertEquals("BAD_REQUEST", json(err).get("code"));
      assertEquals(before, directoryNames(flow));
      for (String relative : List.of("analyses", "reports")) {
         assertFalse(Files.exists(flow.resolve(relative)));
      }
   }

   @Test
   public void reviewWithoutRealCommentsIsAClientError() throws Exception {
      AnalysisFixtures.install(root);
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "analyze";
      command.flowId = "comments-cli";
      command.workflowKind = "sql";
      command.triggerOrigin = "user_supplied";
      command.analysisInputFile = writeAnalysisInput();
      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      Map<String, Object> analyzed = json(out);

      clear();
      command.operation = "review";
      command.analysisId = (String) analyzed.get("analysisId");
      command.reviewer = "reviewer-1";
      command.expectedReportDigest = (String) analyzed.get("reportDigest");
      command.comments = null;
      assertEquals(TestFlowCommand.EXIT_USAGE, command.run());
      assertEquals("BAD_REQUEST", json(err).get("code"));

      clear();
      command.comments = "   ";
      assertEquals(TestFlowCommand.EXIT_USAGE, command.run());
      assertEquals("BAD_REQUEST", json(err).get("code"));
   }

   @Test
   public void staleReviewUsesTheConflictCodeAndLeavesTheFlowUnchanged() throws Exception {
      AnalysisFixtures.install(root);
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "analyze";
      command.flowId = "stale-cli";
      command.workflowKind = "sql";
      command.triggerOrigin = "user_supplied";
      command.analysisInputFile = writeAnalysisInput();
      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      Map<String, Object> analyzed = json(out);
      String analysisId = (String) analyzed.get("analysisId");
      String digest = (String) analyzed.get("reportDigest");

      clear();
      command.operation = "review";
      command.analysisId = analysisId;
      command.reviewer = "reviewer-1";
      command.expectedReportDigest = digest;
      command.comments = "first review";
      assertEquals(TestFlowCommand.EXIT_OK, command.run());

      AnalysisFixtures.changeReportBody(analysisId);
      clear();
      assertEquals(TestFlowCommand.EXIT_CONFLICT, command.run());
      assertEquals(409, ((Number) json(err).get("status")).intValue());
      assertEquals("ANALYSIS_REVIEW_STALE", json(err).get("code"));
   }

   @Test
   public void analyzeSuccessOutputRedactsCallerValues() throws Exception {
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "analyze";
      command.flowId = "redact-cli";
      command.workflowKind = "sql";
      command.triggerOrigin = "user_supplied";
      command.analysisInputFile = writeAnalysisInput("staging api_key=SECRETVALUE12345");

      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      String printed = out.toString(StandardCharsets.UTF_8);
      assertFalse(printed, printed.contains("SECRETVALUE12345"));
      assertTrue(printed, printed.contains("‹masked›"));
   }

   @Test
   public void logAnalyzeWithoutRawLogBlocksWithExactFlowAndNoReport() throws Exception {
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "analyze";
      command.flowId = "blocked-log-cli";
      command.workflowKind = "log";
      command.triggerOrigin = "user_supplied";
      command.analysisInputFile = writeAnalysisInput();

      assertEquals(TestFlowCommand.EXIT_BLOCKED, command.run());
      Map<String, Object> blocked = json(out);
      assertEquals(409, ((Number) blocked.get("status")).intValue());
      assertEquals("ANALYSIS_BLOCKED", blocked.get("code"));
      assertEquals("blocked-log-cli", blocked.get("flowId"));
      assertTrue(blocked.get("blockers").toString()
         .contains("analysis.rawLog.required"));
      assertFalse("a blocked log request must not write a report",
         hasAnalysisReport("blocked-log-cli"));
   }

   @Test
   public void logAnalyzeBelowThreeCategoriesReturnsOnlyTheChecklist() throws Exception {
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "analyze";
      command.flowId = "log-cli-gated";
      command.workflowKind = "log";
      command.triggerOrigin = "user_supplied";
      command.analysisInputFile = writeLogInput("log-cli-gated",
         "2026-11-11T10:00:00Z ERROR java.lang.IllegalStateException: boom");

      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      Map<String, Object> analyzed = json(out);
      Map<?, ?> log = (Map<?, ?>) analyzed.get("log");
      assertNotNull(log);
      assertEquals("missing-evidence-checklist", log.get("reportKind"));
      assertEquals(false, log.get("completeSections"));
      assertNull(analyzed.get("businessTestVerdict"));
   }

   @Test
   public void analyzeBugReturnsTypedProjectionWithoutAllocatingABugId() throws Exception {
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "analyze";
      command.flowId = "bug-cli";
      command.workflowKind = "bug";
      command.triggerOrigin = "user_supplied";
      command.analysisInputFile = writeBugInput();

      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      Map<String, Object> analyzed = json(out);
      assertEquals("bug-cli", analyzed.get("flowId"));
      assertEquals("bug", analyzed.get("workflow"));
      assertNull(analyzed.get("bugId"));
      assertNull(analyzed.get("businessTestVerdict"));
      assertNull(analyzed.get("regression"));
      assertNull(analyzed.get("log"));
      Map<?, ?> bug = (Map<?, ?>) analyzed.get("bug");
      assertNotNull(bug);
      assertEquals("bug-analysis-report", bug.get("reportKind"));
      assertEquals("UNTRIAGED", bug.get("severity"));
      assertEquals("UNTRIAGED", bug.get("priority"));
      assertNotNull(analyzed.get("analysisId"));
      assertNotNull(analyzed.get("reportDigest"));
   }

   @Test
   public void analyzeBugWithMissingEnvironmentReturnsThePartialReport() throws Exception {
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "analyze";
      command.flowId = "bug-cli-missing-env";
      command.workflowKind = "bug";
      command.triggerOrigin = "user_supplied";
      command.analysisInputFile = writeBugInputWithoutEnvironment();

      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      Map<String, Object> analyzed = json(out);
      assertEquals("bug", analyzed.get("workflow"));
      assertNull(analyzed.get("bugId"));
      assertNull(analyzed.get("code"));
      Map<?, ?> bug = (Map<?, ?>) analyzed.get("bug");
      assertEquals("bug-analysis-incomplete", bug.get("reportKind"));
      assertEquals(false, bug.get("completeSections"));
      assertTrue(bug.get("missingInputs").toString().contains("environment"));
      Path analyses = Workspace.open(root, "bug-cli-missing-env").resolve("analyses");
      String markdown = Files.walk(analyses)
         .filter(path -> path.getFileName().toString().equals("report.md"))
         .findFirst()
         .map(path -> {
            try {
               return Files.readString(path, StandardCharsets.UTF_8);
            } catch (IOException e) {
               throw new UncheckedIOException(e);
            }
         })
         .orElseThrow();
      for (String section : io.karatelabs.ext.testflow.analysis.bug.BugAnalysisProjection.SECTIONS) {
         if ("## 人工复核点".equals(section)) {
            continue;
         }
         assertFalse("partial CLI report must not contain " + section,
            markdown.contains(section));
      }
      List<?> reviews = (List<?>) bug.get("humanReviewItems");
      assertFalse(reviews.isEmpty());
      assertTrue(reviews.stream().map(item -> (Map<?, ?>) item)
         .anyMatch(item -> String.valueOf(item.get("item")).contains("environment")));
      for (Object item : reviews) {
         assertEquals(false, ((Map<?, ?>) item).get("checked"));
      }
      assertTrue(markdown, markdown.contains("## 人工复核点\n"));
      assertTrue(markdown, markdown.contains("- [ ] "));
      assertFalse(markdown.contains("- [x]"));
      assertFalse(markdown.contains("- [X]"));
      assertEquals("not_eligible", bug.get("handoffStatus"));
      assertNull(bug.get("executionResult"));
      assertNull(bug.get("releaseDecision"));
   }

   private String writeBugInputWithoutEnvironment() throws Exception {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("title", "支付回调失败");
      inputs.put("version", "2.1.0");
      inputs.put("reproduction_steps", List.of("1. 创建订单"));
      inputs.put("actual_result", "回调返回 500");
      inputs.put("expected_result", "回调返回 200");
      inputs.put("historical_bugs", List.of());
      inputs.put("evidenceRefs", List.of());
      inputs.put("libraryMatches", List.of());
      Path input = root.resolve("bug-input-missing-env.json");
      Files.writeString(input, Json.of(inputs).toStringPretty(), StandardCharsets.UTF_8);
      return input.toString();
   }

   @Test
   public void analyzeBugWithMalformedHistoricalBugReturnsBlockedNotFailed() throws Exception {
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "analyze";
      command.flowId = "bug-cli-bad-history";
      command.workflowKind = "bug";
      command.triggerOrigin = "user_supplied";
      command.analysisInputFile = writeBugInput(Map.of("historical_bugs", List.of(Map.of(
         "symptomTags", List.of("超时"), "modules", List.of("支付")))));

      assertEquals(TestFlowCommand.EXIT_BLOCKED, command.run());
      Map<String, Object> error = json(out);
      assertEquals("ANALYSIS_BLOCKED", error.get("code"));
      assertEquals("bug-cli-bad-history", error.get("flowId"));
      assertTrue(error.get("blockers").toString()
         .contains("analysis.bug.historicalBugs"));
      assertEquals(io.karatelabs.ext.testflow.core.TestFlowState.BLOCKED,
         new io.karatelabs.ext.testflow.core.FlowStore(
            Workspace.open(root, "bug-cli-bad-history")).load().state());
      assertFalse(hasAnalysisReport("bug-cli-bad-history"));
   }

   @Test
   public void analyzeBugWithBlankEvidenceGapReturnsBlockedNotFailed() throws Exception {
      TestFlowCommand command = command(TestFlowService.at(root));
      command.operation = "analyze";
      command.flowId = "bug-cli-bad-gap";
      command.workflowKind = "bug";
      command.triggerOrigin = "user_supplied";
      command.analysisInputFile = writeBugInput(Map.of("evidence_gaps", List.of("")));

      assertEquals(TestFlowCommand.EXIT_BLOCKED, command.run());
      Map<String, Object> error = json(out);
      assertEquals("ANALYSIS_BLOCKED", error.get("code"));
      assertTrue(error.get("blockers").toString().contains("analysis.bug.evidenceGaps"));
      assertFalse(hasAnalysisReport("bug-cli-bad-gap"));
   }

   private String writeBugInput() throws Exception {
      return writeBugInput(Map.of());
   }

   private String writeBugInput(Map<String, Object> overrides) throws Exception {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("title", "支付回调失败");
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("reproduction_steps", List.of("1. 创建订单"));
      inputs.put("actual_result", "回调返回 500");
      inputs.put("expected_result", "回调返回 200");
      inputs.put("historical_bugs", List.of());
      inputs.put("evidenceRefs", List.of());
      inputs.put("libraryMatches", List.of());
      inputs.putAll(overrides);
      Path input = root.resolve("bug-input-" + System.nanoTime() + ".json");
      Files.writeString(input, Json.of(inputs).toStringPretty(), StandardCharsets.UTF_8);
      return input.toString();
   }

   private String writeAnalysisInput() throws Exception {
      return writeAnalysisInput("staging");
   }

   private String writeAnalysisInput(String environment) throws Exception {
      Path input = root.resolve("analysis-input.json");
      Files.writeString(input, Json.of(Map.of(
         "workflowVersion", "1.0",
         "environment", environment,
         "version", "2.1.0",
         "sql", "SELECT id FROM orders WHERE id = 1",
         "has_explain", false,
         "verificationStatus", "insufficient_evidence",
         "evidenceRefs", List.of(),
         "libraryMatches", List.of())).toStringPretty(), StandardCharsets.UTF_8);
      return input.toString();
   }

   private String writeLogInput(String name, String rawLog) throws Exception {
      Path input = root.resolve(name + "-input.json");
      Files.writeString(input, Json.of(Map.of(
         "workflowVersion", "1.0",
         "environment", "staging",
         "version", "2.1.0",
         "raw_log", rawLog,
         "evidenceRefs", List.of(),
         "libraryMatches", List.of())).toStringPretty(), StandardCharsets.UTF_8);
      return input.toString();
   }

   private boolean hasAnalysisReport(String analysisFlowId) throws IOException {
      Path analyses = root.resolve("test-flows").resolve(analysisFlowId).resolve("analyses");
      if (!Files.isDirectory(analyses)) {
         return false;
      }
      try (var stream = Files.walk(analyses)) {
         return stream.anyMatch(path -> path.getFileName().toString().equals("report.json"));
      }
   }

   private String writeAnalysisInputWithoutEnvironment() throws Exception {
      Path input = root.resolve("analysis-input-missing-env.json");
      Files.writeString(input, Json.of(Map.of(
         "workflowVersion", "1.0",
         "version", "2.1.0",
         "sql", "SELECT id FROM orders WHERE id = 1",
         "has_explain", false,
         "verificationStatus", "insufficient_evidence",
         "evidenceRefs", List.of(),
         "libraryMatches", List.of())).toStringPretty(), StandardCharsets.UTF_8);
      return input.toString();
   }

   private TestFlowCommand command(TestFlowService service) {
      TestFlowCommand command = new TestFlowCommand();
      command.root = root.toString();
      command.out = new PrintStream(out, true, StandardCharsets.UTF_8);
      command.err = new PrintStream(err, true, StandardCharsets.UTF_8);
      command.serviceFactory = path -> service;
      return command;
   }

   private void clear() {
      out.reset();
      err.reset();
   }

   private static boolean isEmptyDirectory(Path directory) throws IOException {
      try (var stream = Files.list(directory)) {
         return stream.findAny().isEmpty();
      }
   }

   private static List<String> directoryNames(Path root) throws IOException {
      List<String> names = new ArrayList<>();
      try (var stream = Files.list(root)) {
         stream.filter(Files::isDirectory)
            .forEach(path -> names.add(path.getFileName().toString()));
      }
      names.sort(String::compareTo);
      return names;
   }

   private void writeDocument() throws IOException {      Path document = root.resolve("docs/prd.md");
      Files.createDirectories(document.getParent());
      Files.writeString(document, String.join("\n",
         "# Orders",
         "",
         "## Delete",
         "",
         "Delete is restricted.",
         "",
         "THE SYSTEM SHALL allow supervisors to delete pending orders.",
         "",
         "Failure returns an error."), StandardCharsets.UTF_8);
   }

   private Map<String, Object> validReport() {
      Map<String, Object> report = ClarificationFixtures.confirmedP0();
      @SuppressWarnings("unchecked")
      Map<String, Object> confirmed = (Map<String, Object>)
         ((List<?>) report.get("confirmed_items")).get(0);
      confirmed.put("source", "docs/prd.md#L7");
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> questions = (List<Map<String, Object>>) report.get("questions");
      questions.add(ClarificationFixtures.question("Q002", "展示", "空状态文案是什么？", "订单列表",
         "P1", "非阻断", "", "", ClarificationFixtures.resolution("open", "", "")));
      report.put("excluded_items", new ArrayList<>(List.of(
         ClarificationFixtures.excludedItem("N001", "导出功能本期不纳入", "后续版本", "Plan 03"))));
      report.put("admission", ClarificationFixtures.admission("有条件开测", true, false,
         "P1 风险待确认：空状态文案是什么？"));
      return report;
   }

   private Map<String, Object> record(String approvalId) {
      Workspace workspace = Workspace.open(root, "flow-1");
      Path path = workspace.resolve("approvals/requirements-" + approvalId + ".json");
      try {
         return asMap(Json.parseStrict(Files.readString(path)));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private Map<String, Object> caseRecord(String approvalId) {
      Workspace workspace = Workspace.open(root, "flow-1");
      Path path = workspace.resolve("approvals/cases-" + approvalId + ".json");
      try {
         return asMap(Json.parseStrict(Files.readString(path)));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private long approvalFileCount() {
      Path directory = root.resolve("test-flows/flow-1/approvals");
      if (!Files.isDirectory(directory)) {
         return 0;
      }
      try (var stream = Files.list(directory)) {
         return stream.filter(Files::isRegularFile).count();
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   @Test
   public void promptTestAndPromptReviewReachTheProductionServiceRoutes() throws Exception {
      PromptFixtures.install(root);
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request,
         io.karatelabs.ext.testflow.core.TestFlowState.STATIC_VERIFYING);
      TestFlowService service = new TestFlowService(root,
         new PromptFixtures.ScriptedRunner());

      TestFlowCommand command = new TestFlowCommand();
      command.root = root.toString();
      command.out = new PrintStream(out, true, StandardCharsets.UTF_8);
      command.err = new PrintStream(err, true, StandardCharsets.UTF_8);
      command.env = name -> null;
      command.serviceFactory = path -> service;
      command.operation = "prompt-test";
      command.flowId = PromptFixtures.MAIN_FLOW_ID;

      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      Map<String, Object> tested = json(out);
      assertEquals("prompt", tested.get("workflow"));
      assertEquals("COMPLETE", tested.get("status"));
      String analysisId = (String) tested.get("analysisId");
      String digest = (String) tested.get("reportDigest");
      assertNotNull(analysisId);
      assertNotNull(digest);

      out.reset();
      TestFlowCommand review = new TestFlowCommand();
      review.root = root.toString();
      review.out = new PrintStream(out, true, StandardCharsets.UTF_8);
      review.err = new PrintStream(err, true, StandardCharsets.UTF_8);
      review.env = name -> null;
      review.serviceFactory = path -> service;
      review.operation = "prompt-review";
      review.flowId = PromptFixtures.MAIN_FLOW_ID;
      review.analysisId = analysisId;
      review.expectedReportDigest = digest;
      review.reviewer = "reviewer-cli";
      review.comments = "CLI human confirmation";
      review.conclusion = "通过";
      assertEquals(TestFlowCommand.EXIT_OK, review.run());
      assertEquals("confirmed", json(out).get("reviewStatus"));

      out.reset();
      TestFlowCommand status = new TestFlowCommand();
      status.root = root.toString();
      status.out = new PrintStream(out, true, StandardCharsets.UTF_8);
      status.err = new PrintStream(err, true, StandardCharsets.UTF_8);
      status.env = name -> null;
      status.serviceFactory = path -> service;
      status.operation = "prompt-review-status";
      status.flowId = PromptFixtures.MAIN_FLOW_ID;
      assertEquals(TestFlowCommand.EXIT_OK, status.run());
      assertEquals("confirmed", json(out).get("reviewStatus"));
      assertEquals("通过", json(out).get("confirmedConclusion"));

      out.reset();
      TestFlowCommand blocked = new TestFlowCommand();
      blocked.root = root.toString();
      blocked.out = new PrintStream(out, true, StandardCharsets.UTF_8);
      blocked.err = new PrintStream(err, true, StandardCharsets.UTF_8);
      blocked.env = name -> null;
      blocked.serviceFactory = path -> service;
      blocked.operation = "prompt-test";
      blocked.flowId = PromptFixtures.MAIN_FLOW_ID;
      blocked.promptProvider = "other-provider";
      assertEquals(TestFlowCommand.EXIT_BLOCKED, blocked.run());
      assertEquals("BLOCKED", json(out).get("status"));
   }

   @Test
   public void shippedCliCanCreateScopedPromptApprovalsAndRunThePromptWorkflow() throws Exception {
      ApprovalFixtures.install(root);
      ApprovalFixtures.validRWithDesignEvidenceAndPromptScope(
         DesignFixtures.generalDesignEvidence(),
         io.karatelabs.ext.testflow.analysis.prompt.PromptScopeParser
            .parseRequirementScope(promptRequirementScopeMap()));
      TestFlowService service = new TestFlowService(root);
      Path requirementScope = writeJson(root.resolve("prompt-r-scope.json"),
         promptRequirementScopeMap());
      Path testScope = writeJson(root.resolve("prompt-t-scope.json"), promptTestScopeMap());

      TestFlowCommand rStatus = command(service, "status");
      rStatus.promptRScopeFile = root.relativize(requirementScope).toString();
      assertEquals(TestFlowCommand.EXIT_OK, rStatus.run());
      Map<String, Object> rStatusJson = json(out);
      String rDigest = (String) rStatusJson.get("requirementsDigest");
      assertNotNull(rDigest);
      assertNotNull(rStatusJson.get("promptRequirementScope"));

      out.reset();
      TestFlowCommand rApprove = command(service, "approve");
      rApprove.actor = "tester";
      rApprove.origin = "cli";
      rApprove.digest = rDigest;
      rApprove.acceptedRiskIds = List.of("Q002");
      rApprove.acceptedExclusionIds = List.of("N001");
      rApprove.comments = "CLI scoped R approval";
      rApprove.promptRScopeFile = root.relativize(requirementScope).toString();
      assertEquals(TestFlowCommand.EXIT_OK, rApprove.run());
      io.karatelabs.ext.testflow.core.ApprovalRecord requirements =
         service.approvals().requirementsApproval(PromptFixtures.MAIN_FLOW_ID);
      assertNotNull(requirements);
      assertTrue(requirementSnapshotHasScope(requirements));

      DesignFixtures.installDesignAfterRequirementsApproval(root);
      List<String> selected = ApprovalFixtures.selectedFormalIds(
         ApprovalFixtures.workspace());
      CaseApprovalRequest.ExecutionPolicy policy = ApprovalFixtures.validPolicy();
      out.reset();
      TestFlowCommand tStatus = command(service, "status");
      applyPolicy(tStatus, policy);
      tStatus.selectedCaseIds = selected;
      tStatus.promptTScopeFile = root.relativize(testScope).toString();
      assertEquals(TestFlowCommand.EXIT_OK, tStatus.run());
      Map<String, Object> tStatusJson = json(out);
      String tDigest = (String) tStatusJson.get("casesDigest");
      assertEquals(service.approvals().currentCasesDigest(PromptFixtures.MAIN_FLOW_ID,
         selected, policy, promptTestScope()), tDigest);
      assertNotNull(tStatusJson.get("promptTestScope"));

      out.reset();
      TestFlowCommand tApprove = command(service, "approve");
      applyPolicy(tApprove, policy);
      tApprove.actor = "tester";
      tApprove.origin = "cli";
      tApprove.digest = tDigest;
      tApprove.selectedCaseIds = selected;
      tApprove.acceptedAuditFindingIds = ApprovalFixtures.nonBlockingFindingIds(
         ApprovalFixtures.workspace());
      tApprove.acceptedCandidateCaseIds = ApprovalFixtures.candidateIds(
         ApprovalFixtures.workspace());
      tApprove.comments = "CLI scoped T approval";
      tApprove.promptTScopeFile = root.relativize(testScope).toString();
      assertEquals(TestFlowCommand.EXIT_OK, tApprove.run());

      advanceToStaticVerifying();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();
      TestFlowService promptService = new TestFlowService(root, runner);
      out.reset();
      TestFlowCommand promptTest = command(promptService, "prompt-test");
      assertEquals(TestFlowCommand.EXIT_OK, promptTest.run());
      Map<String, Object> tested = json(out);
      assertEquals("COMPLETE", tested.get("status"));
      String analysisId = (String) tested.get("analysisId");
      String reportDigest = (String) tested.get("reportDigest");

      out.reset();
      TestFlowCommand badReview = command(promptService, "prompt-review");
      badReview.analysisId = analysisId;
      badReview.expectedReportDigest = reportDigest;
      badReview.reviewer = "model";
      badReview.comments = "internal actor";
      badReview.conclusion = "通过";
      assertEquals(TestFlowCommand.EXIT_USAGE, badReview.run());

      out.reset();
      TestFlowCommand review = command(promptService, "prompt-review");
      review.analysisId = analysisId;
      review.expectedReportDigest = reportDigest;
      review.reviewer = "reviewer-cli";
      review.comments = "CLI human confirmation password=secret123";
      review.conclusion = "通过";
      assertEquals(TestFlowCommand.EXIT_OK, review.run());
      assertEquals("confirmed", json(out).get("reviewStatus"));
      assertFalse(json(out).get("comments").toString().contains("secret123"));

      out.reset();
      TestFlowCommand reviewStatus = command(promptService, "prompt-review-status");
      reviewStatus.analysisId = analysisId;
      assertEquals(TestFlowCommand.EXIT_OK, reviewStatus.run());
      assertEquals("confirmed", json(out).get("reviewStatus"));
      assertFalse(json(out).get("comments").toString().contains("secret123"));

      out.reset();
      TestFlowCommand testStatus = command(promptService, "prompt-test-status");
      assertEquals(TestFlowCommand.EXIT_OK, testStatus.run());
      assertEquals("COMPLETE", json(out).get("reportStatus"));
      assertNotNull(json(out).get("runIds"));
   }

   private TestFlowCommand command(TestFlowService service, String operation) {
      return command(root, service, operation);
   }

   private TestFlowCommand command(Path projectRoot, TestFlowService service, String operation) {
      TestFlowCommand command = new TestFlowCommand();
      command.root = projectRoot.toString();
      command.out = new PrintStream(out, true, StandardCharsets.UTF_8);
      command.err = new PrintStream(err, true, StandardCharsets.UTF_8);
      command.env = name -> null;
      command.serviceFactory = path -> service;
      command.operation = operation;
      command.flowId = PromptFixtures.MAIN_FLOW_ID;
      return command;
   }

   @Test
   public void irrelevantPromptScopeAtTheWrongGateAndEmptyTSelectionAreUsageErrors()
      throws Exception {
      ApprovalFixtures.install(root);
      TestFlowService service = new TestFlowService(root);
      Path tScope = writeJson(root.resolve("t-scope.json"), promptTestScopeMap());
      TestFlowCommand tAtRGate = command(service, "approve");
      tAtRGate.promptTScopeFile = tScope.toString();
      assertEquals(TestFlowCommand.EXIT_USAGE, tAtRGate.run());

      Path tRoot = temp.newFolder("wrong-gate-t").toPath();
      DesignFixtures.installCaseReview(tRoot);
      TestFlowService tService = new TestFlowService(tRoot);
      Path rScope = writeJson(tRoot.resolve("r-scope.json"), promptRequirementScopeMap());
      TestFlowCommand rAtTGate = command(tRoot, tService, "approve");
      rAtTGate.promptRScopeFile = rScope.toString();
      assertEquals(TestFlowCommand.EXIT_USAGE, rAtTGate.run());

      Path statusRoot = temp.newFolder("empty-t-selection").toPath();
      DesignFixtures.installCaseReview(statusRoot);
      TestFlowService statusService = new TestFlowService(statusRoot);
      Path statusScope = writeJson(statusRoot.resolve("t-scope.json"),
         promptTestScopeMap());
      TestFlowCommand status = command(statusRoot, statusService, "status");
      status.promptTScopeFile = statusScope.toString();
      assertEquals(TestFlowCommand.EXIT_USAGE, status.run());
   }

   @Test
   public void statusOfABlockedFlowIsAReadOnlySuccess() throws Exception {
      ApprovalFixtures.install(root);
      Workspace workspace = Workspace.open(root, PromptFixtures.MAIN_FLOW_ID);
      FlowStore store = new FlowStore(workspace);
      TestFlowStateMachine machine = new TestFlowStateMachine();
      store.update(flow -> machine.transition(flow,
         io.karatelabs.ext.testflow.core.TestFlowState.BLOCKED));
      TestFlowCommand status = command(new TestFlowService(root), "status");

      assertEquals(TestFlowCommand.EXIT_OK, status.run());
      assertEquals("BLOCKED", json(out).get("state"));
   }

   private static void applyPolicy(TestFlowCommand command,
                                   CaseApprovalRequest.ExecutionPolicy policy) {
      command.targetEnvironment = policy.targetEnvironment();
      command.allowedHosts = policy.allowedHosts();
      command.protocols = policy.protocols();
      command.browsers = policy.browsers();
      command.accountRoles = policy.accountRoles();
      command.secretReferences = policy.secretReferences();
      command.allowedWriteCaseIds = policy.allowedWriteCaseIds();
      command.allowedCleanupCaseIds = policy.allowedCleanupCaseIds();
      command.mockPolicy = policy.mockPolicy();
      command.maxRetries = policy.maxRetries();
      command.maxRepairs = policy.maxRepairs();
   }

   private void advanceToStaticVerifying() throws Exception {
      Workspace workspace = Workspace.open(root, PromptFixtures.MAIN_FLOW_ID);
      FlowStore store = new FlowStore(workspace);
      TestFlowStateMachine machine = new TestFlowStateMachine();
      store.update(flow -> machine.transition(flow,
         io.karatelabs.ext.testflow.core.TestFlowState.AUTHORING));
      store.update(flow -> machine.transition(flow,
         io.karatelabs.ext.testflow.core.TestFlowState.VALIDATING_AUTHORING));
      store.update(flow -> machine.transition(flow,
         io.karatelabs.ext.testflow.core.TestFlowState.STATIC_VERIFYING));
   }

   private boolean requirementSnapshotHasScope(
      io.karatelabs.ext.testflow.core.ApprovalRecord approval) throws Exception {
      Workspace workspace = Workspace.open(root, PromptFixtures.MAIN_FLOW_ID);
      Object parsed = Json.parseStrict(Files.readString(workspace.resolve(
         approval.snapshot().path()), StandardCharsets.UTF_8));
      return parsed instanceof Map<?, ?> map && map.get("promptScope") instanceof Map<?, ?>;
   }

   private static Map<String, Object> promptRequirementScopeMap() {
      List<Map<String, Object>> samples = new ArrayList<>();
      for (PromptTestRequest.Sample sample : PromptFixtures.samples()) {
         samples.add(sample.toMap());
      }
      return new LinkedHashMap<>(Map.of(
         "prompt", PromptFixtures.PROMPT,
         "promptVersion", PromptFixtures.PROMPT_VERSION,
         "goals", PromptFixtures.completeGoals().answers(),
         "samples", samples));
   }

   private static Map<String, Object> promptTestScopeMap() {
      return new LinkedHashMap<>(Map.of(
         "sampleMatrix", PromptFixtures.sampleMatrix(),
         "provider", PromptFixtures.PROVIDER,
         "model", PromptFixtures.MODEL,
         "independentRuns", PromptFixtures.RUNS,
         "budget", PromptFixtures.BUDGET));
   }

   private static io.karatelabs.ext.testflow.core.PromptTestScope promptTestScope() {
      return new io.karatelabs.ext.testflow.core.PromptTestScope(
         PromptFixtures.sampleMatrix(), PromptFixtures.PROVIDER, PromptFixtures.MODEL,
         PromptFixtures.RUNS, PromptFixtures.BUDGET);
   }

   private static Path writeJson(Path path, Map<String, Object> value) throws Exception {
      Files.writeString(path, Json.of(value).toStringPretty(), StandardCharsets.UTF_8);
      return path;
   }

   private static Map<String, Object> json(ByteArrayOutputStream stream) {
      return asMap(Json.parseStrict(stream.toString(StandardCharsets.UTF_8)));
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> asMap(Object value) {
      assertTrue("expected a map but was " + value, value instanceof Map);
      return (Map<String, Object>) value;
   }

   private static final class ScriptedStageExecutor implements TestFlowStageExecutor {
      private final byte[] report;
      private volatile boolean fail;

      private ScriptedStageExecutor(Map<String, Object> report) {
         this.report = (Json.of(report).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8);
      }

      void failNext() {
         this.fail = true;
      }

      @Override
      public StageResult execute(StageContext context) {
         if (fail) {
            return new StageResult(context.flowId(), context.stageRunId(),
               StageResult.Status.FAILED, null, null, "scripted clarification failure",
               List.of(), null, context.stageOutputDir(), List.of(), List.of());
         }
         Path output = context.stageOutputDir().resolve("clarification-report.json");
         try {
            Files.createDirectories(output.getParent());
            Files.write(output, report);
         } catch (IOException e) {
            throw new UncheckedIOException("cannot write scripted clarification report", e);
         }
         return new StageResult(context.flowId(), context.stageRunId(),
            StageResult.Status.COMPLETED, "clarification", "scripted", null,
            List.of(new ArtifactRef("clarification-report.json", Sha256.a(report),
               report.length)), null, context.stageOutputDir(), List.of(), List.of());
      }
   }
}
