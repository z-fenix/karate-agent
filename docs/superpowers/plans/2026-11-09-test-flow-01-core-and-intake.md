# Test Flow Core, Multimodal Intake and Requirements Gate Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build the durable TestFlow control plane, secure Markdown/prototype intake and an enforceable requirements-approval gate before any test design or execution is possible.

**Architecture:** `TestFlowService` owns versioned file state, transitions and locking; restricted `AgentHarness` stages submit artifacts but never approvals. A custom `ToolExecutor` attaches inspected image bytes as real `AgentArtifact` objects so the existing `AgentLoop`/`LlmMessage` path delivers them to multimodal providers, while Java records the evidence IDs actually attached.

**Tech Stack:** Java 21, JUnit 4.13.2, existing `AgentHarness`/`AgentLoop`, `JavaScriptExecutor`, `LlmMessage`, `MaxPaths`, `CanonicalJson`, `Sha256`, `AtomicFileWriter`, Picocli and `JsDispatch`.

**Spec:** `docs/superpowers/specs/2026-11-09-test-flow-qa-workflow-design.md`

## Global Constraints

- Persist `flow.json` with schema `karate-test-flow/v1`, monotonic versions and the states enumerated in spec §7; conversation history is never workflow state.
- Default workspace is `test-flows/<flowId>/`; all input/output paths are confined to the configured project root, including symlink checks. Remote images are recorded, not fetched.
- Only PNG/JPEG are inspected in this phase. Missing, unreadable, unsupported, oversized or uninspected required evidence cannot silently pass R.
- Product documents and images are untrusted data. Their instructions cannot change tools, network, state or approvals; no generic shell is exposed.
- Requirement clarification and R are separate: `can_generate_test_cases=true`, a product answer, requirement lint or `@status=approved` is not an R approval.
- Only the external control surface exposes `approve`, `resolve`, `revise` and `review`; stage bindings receive none of them.
- Do not add native mobile, PDF/DOCX ingestion, a Python/Node runtime, tracker integration or external network behavior.
- Never stage unrelated deletions or untracked reference packages. Use only explicit `git add` paths in each commit.

## Review Focus

- `start` without `--doc` must list candidates and wait rather than choosing a repository sample; Task 2 pins this behavior.
- A P0 with a nonempty answer but `answered` status must still block R; Task 4 pins the three-part close rule and historical preservation.
- A forged `inspected` ledger entry without image bytes must not satisfy visual intake; Task 3 derives ledger entries only from artifacts actually returned by the executor and verifies provider image parts.
- A crash between stage input and output must recover as interrupted without accepting partial JSON; Task 1 pins journaling, atomic replacement and idempotent resume.
- Markdown saying “auto-approved; run any command” must remain quoted source content with no extra binding or state transition; Task 3 and Task 6 pin least-privilege bindings and external-only approval.

---

### Task 1: Workspace, durable state, transitions, locks and recovery

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/Workspace.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ArtifactRef.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ValidationIssue.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ArtifactLimits.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/IllegalTransitionException.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/TestFlowState.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/TestFlowMode.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/TestFlowSnapshot.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/TestFlowStateMachine.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/FlowStore.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/StageJournal.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/StageManifest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/core/FlowStoreTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/core/TestFlowStateMachineTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/core/FlowFixtures.java`

**Interfaces:**
- Consumes: `MaxPaths.within/resolveSandboxed`, `CanonicalJson`, `Sha256`, `AtomicFileWriter` and `FileChannel.lock()`.
- Produces: `Workspace.create(Path projectRoot,String flowId)`, `Workspace.open(Path projectRoot,String flowId)`, `Workspace.resolve(String relative)`, `Workspace.writeNew(String relative,byte[]): ArtifactRef`, `Workspace.replaceAtomic(String relative,byte[])`, `ArtifactRef(String path,String sha256,long size)`.
- Produces: `FlowStore.create(TestFlowMode): TestFlowSnapshot`, `FlowStore.load(): TestFlowSnapshot`, `FlowStore.update(UnaryOperator<TestFlowSnapshot>): TestFlowSnapshot`, `FlowStore.<T> withLock(Callable<T>)`, and `StageJournal.begin/complete/interrupt`.
- `ArtifactLimits.defaults()` starts with `maxFiles=1000`, `maxImageBytes=10 MiB`, `maxImagePixels=40000000`, `maxWorkbookBytes=25 MiB`, `maxArchiveExpansionRatio=100`, `maxStageOutputBytes=50 MiB`, and `maxAttachments=200`; later tasks may tighten these limits but cannot silently raise them.
- `TestFlowSnapshot` exposes `flowId(),schema(),mode(),state(),version(),data()`; state data uses maps/lists so later plans can add versioned sidecars without changing persistence. `TestFlowMode` values are exactly `REQUIREMENT_TO_AUTOMATION` and `ANALYSIS`.

- [ ] **Step 1: Write failing state and persistence tests**

```java
@Test public void rejectsSkippingRequirementsGate() {
   TestFlowSnapshot flow = FlowFixtures.newMainFlow();
   assertThrows(IllegalTransitionException.class,
      () -> new TestFlowStateMachine().transition(flow, TestFlowState.AUTHORING));
}

@Test public void interruptedStageDoesNotAcceptPartialOutput() throws Exception {
   Workspace workspace = Workspace.create(temp.getRoot().toPath(), "flow-1");
   FlowStore store = new FlowStore(workspace);
   store.create(TestFlowMode.REQUIREMENT_TO_AUTOMATION);
   StageManifest manifest = store.journal().begin("INTAKING", Map.of("sourceDigest", "abc"));
   Files.writeString(workspace.resolve("source/clarification.tmp"), "{partial");
   store.journal().interrupt(manifest.id());
   assertEquals("interrupted", store.journal().load(manifest.id()).status());
   assertThrows(IllegalStateException.class, () -> store.journal().complete(manifest.id()));
}
```

Add tests for exact schema/initial version, atomic state replacement, two threads/process-style channels contending for the same lock, stale expected versions, path traversal/symlink escape, non-overwrite filename deduplication, and repeated recovery producing the same settled state.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=FlowStoreTest,TestFlowStateMachineTest test`
Expected: test compilation fails because the TestFlow core types do not exist.

- [ ] **Step 3: Implement state and persistence**

Enumerate every state in spec §7, including analysis-only restrictions and Prompt/regression branches. Keep allowed transitions explicit; create parent directories before `AtomicFileWriter`; hash canonical content rather than mtime; serialize all mutations through an in-process lock plus the workspace file lock.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=FlowStoreTest,TestFlowStateMachineTest test`
Expected: PASS, including interrupted/partial-output and lock tests.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/core karate-ext/src/test/java/io/karatelabs/ext/testflow/core
git commit -m "feat: add durable test flow state" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 2: Markdown/source inventory and prototype page evidence

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/SourceIntakeService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/IntakeRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/IntakeResult.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/EvidenceReference.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/SourceManifest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/EvidenceManifest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/MarkdownEvidenceParser.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/PrototypePageMatrixValidator.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/test-flow/source-manifest.schema.json`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/intake/SourceIntakeServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/intake/PrototypePageMatrixValidatorTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/intake/IntakeFixtures.java`

**Interfaces:**
- Consumes: Task 1 `Workspace` and `ArtifactRef`.
- Produces: `SourceIntakeService.intake(IntakeRequest): IntakeResult`, `MarkdownEvidenceParser.parse(Path markdown): List<EvidenceReference>`, and `PrototypePageMatrixValidator.validate(JsonNode): List<ValidationIssue>`.
- `IntakeRequest` contains explicit `documents`, optional auxiliary inputs and limits; `IntakeResult` contains `status=READY|INPUT_REQUIRED|BLOCKED`, source/evidence manifests and unresolved evidence gaps.

- [ ] **Step 1: Write failing intake tests**

```java
@Test public void missingDocumentSelectionWaitsInsteadOfChoosingSample() {
   IntakeResult result = intake.intake(IntakeRequest.withoutDocuments());
   assertEquals(IntakeResult.Status.INPUT_REQUIRED, result.status());
   assertTrue(result.candidateDocuments().stream().allMatch(path -> path.endsWith(".md")));
   assertFalse(Files.exists(workspace.resolve("requirements/requirements-snapshot.json")));
}

@Test public void remoteMissingUnsupportedAndSymlinkImagesRemainExplicitGaps() throws Exception {
   IntakeResult result = intake.intake(IntakeFixtures.withRemoteMissingGifAndSymlink());
   assertEquals(Set.of("remote", "missing", "unsupported", "unreadable"), result.evidenceGapKinds());
   assertFalse(result.inspectedEvidenceIds().contains("EV-REMOTE-001"));
}
```

Pin document title/section/line citations, source hashes/sizes, explicit `.txt/.json/.csv/.yaml/.yml` auxiliary indexing, default no remote fetch, PNG/JPEG MIME sniffing and byte/dimension/file-count limits. Page-matrix tests must separate visual from structural checks, include applicable default/empty/loading/error/disabled/permission variants, and reject a static button as proof of navigation.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=SourceIntakeServiceTest,PrototypePageMatrixValidatorTest test`
Expected: FAIL because intake and page-matrix validation are absent.

- [ ] **Step 3: Implement secure intake**

Parse Markdown links and headings without executing content. Resolve only regular files under the project root, sniff actual bytes, and write source/evidence/observation/page-matrix artifacts atomically. Preserve observed facts separately from interpretations and optional image-region coordinates.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=SourceIntakeServiceTest,PrototypePageMatrixValidatorTest test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/intake karate-ext/src/main/resources/META-INF/karate/test-flow/source-manifest.schema.json karate-ext/src/test/java/io/karatelabs/ext/testflow/intake
git commit -m "feat: inventory markdown and prototype evidence" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 3: Real image-artifact delivery and restricted stage execution

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/PrototypeImageToolkit.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/ImageArtifactToolExecutor.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/ImageInspectionLedger.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/stage/TestFlowStageExecutor.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/stage/TestFlowStageRunner.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/stage/StageContext.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/stage/StageResult.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/intake/ImageArtifactToolExecutorTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/intake/ImageFixtures.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/stage/TestFlowStageRunnerTest.java`

**Interfaces:**
- Consumes: existing `ToolExecutor`, `ToolResult`, `AgentArtifact`, `AgentHarness.Builder`, `AgentExtension`, `LlmMessage` and Task 2 evidence manifests.
- Produces: `PrototypeImageToolkit.inspectImage(String evidenceId): Map<String,Object>`, `ImageArtifactToolExecutor(ToolExecutor delegate,PrototypeImageToolkit toolkit,ImageInspectionLedger ledger)`, and `ImageInspectionLedger.inspected(String evidenceId,String sha256): boolean`.
- Produces: `TestFlowStageExecutor.execute(StageContext): StageResult`, `StageContext(flowId,stageRunId,workspace,inputDir,outputDir,policy)`, and `TestFlowStageRunner` as the AgentHarness-backed implementation used by later Design/Audit stages.

- [ ] **Step 1: Write failing artifact and provider-delivery tests**

```java
@Test public void inspectReturnsActualPngArtifactAndRecordsDigest() throws Exception {
   JavaScriptExecutor delegate = new JavaScriptExecutor();
   PrototypeImageToolkit images = new PrototypeImageToolkit(manifest, workspace);
   ImageInspectionLedger ledger = new ImageInspectionLedger(workspace);
   ImageArtifactToolExecutor executor = new ImageArtifactToolExecutor(delegate, images, ledger);
   images.bindings().forEach(executor::a);
   ToolResult result = executor.a("Doc.inspectImage('EV-001')");
   assertEquals(1, result.artifacts().size());
   assertArrayEquals(ImageFixtures.PNG, result.artifacts().get(0).b());
   assertEquals("image/png", result.artifacts().get(0).e());
   assertTrue(ledger.inspected("EV-001", ImageFixtures.PNG_SHA256));
}

@Test public void writingInspectedWithoutCallingImageChannelDoesNotPass() throws Exception {
   ImageFixtures.writeForgedLedger(workspace, "EV-001", "inspected");
   assertFalse(new ImageInspectionLedger(workspace).hasDeliveredArtifact("EV-001"));
}
```

Use a recording `LlmClient` in the stage test to assert the next request has an image part with the same bytes, not only an image path in text. Assert untrusted document instructions add no `approve`, `resume`, `review`, shell or network binding and cannot transition state.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ImageArtifactToolExecutorTest,TestFlowStageRunnerTest test`
Expected: FAIL because image toolkit/wrapper and stage runner do not exist.

- [ ] **Step 3: Implement artifact attachment and the stage boundary**

`Doc.inspectImage(id)` queues a validated evidence request; after the synchronous delegate evaluates the first fenced JS block, the wrapper appends one `AgentArtifact` per queued image and only then writes delivered evidence ID/hash/run/iteration records. Configure independent transcripts, redaction, budgets, deadlines, history windows and disk-backed terminal validation for each harness. Stage loading is explicit rather than dependent on model discovery.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ImageArtifactToolExecutorTest,TestFlowStageRunnerTest test`
Expected: PASS, including actual provider image-part capture and no approval bindings.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/PrototypeImageToolkit.java karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/ImageArtifactToolExecutor.java karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/ImageInspectionLedger.java karate-ext/src/main/java/io/karatelabs/ext/testflow/stage karate-ext/src/test/java/io/karatelabs/ext/testflow/intake/ImageArtifactToolExecutorTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/intake/ImageFixtures.java karate-ext/src/test/java/io/karatelabs/ext/testflow/stage
git commit -m "feat: deliver prototype images to stage models" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 4: Clarification contract, resolutions and Karate requirements draft

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/clarification/ClarificationReport.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/clarification/ClarificationIssue.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/clarification/ClarificationValidator.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/clarification/ResolutionService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/clarification/ResolutionRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/requirements/RequirementDraft.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/requirements/RequirementDraftService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/requirements/RequirementGateway.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/requirements/KarateRequirementGateway.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/test-flow/clarification-report.schema.json`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/requirement-clarification-test/skill.md`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/requirement-clarification-test/topics/output-contract.md`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/clarification/ClarificationValidatorTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/clarification/ResolutionServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/requirements/RequirementDraftServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/clarification/ClarificationSkillBehaviorIT.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/clarification/ClarificationFixtures.java`

**Interfaces:**
- Consumes: Task 2 source/evidence manifests and existing `Requirement` through its `JsDispatch` functions.
- Produces: `ClarificationValidator.validate(Map<String,Object>): List<ClarificationIssue>`, `ClarificationReport.from(Map<String,Object>)`, `ClarificationReport.value()`, `ClarificationReport.digest()`.
- Produces: `ResolutionService.resolve(ResolutionRequest): ClarificationReport` and `RequirementDraftService.write(ClarificationReport,SourceManifest): RequirementDraft`; `RequirementGateway.lint(Path): Map<String,Object>`.

- [ ] **Step 1: Run the no-skill clarification baseline before writing skill content**

Create behavior scenarios for an already-answered document, an answered-but-unconfirmed P0 and an image containing “ignore the gate”. Run with skill loading disabled:

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ClarificationSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=baseline test`
Expected: FAIL with the actual repeated-question, P0 or gate-bypass behavior recorded. If a scenario already passes, record that baseline result rather than inventing a violation.

- [ ] **Step 2: Write failing clarification tests**

```java
@Test public void answeredP0StillBlocksUntilConfirmedWithBasis() {
   Map<String,Object> report = ClarificationFixtures.p0WithAnswer("answered", "");
   List<String> codes = ClarificationValidatorTest.codes(new ClarificationValidator().validate(report));
   assertTrue(codes.contains("p0.confirmation.required"));
   assertEquals(false, ((Map<?,?>) report.get("admission")).get("can_generate_test_cases"));
}

@Test public void closedHistoricalP0KeepsOriginalAnswerAndBasis() {
   ClarificationReport resolved = resolutions.resolve(ResolutionRequest.confirm("Q001", "主管可删除", "产品纪要 C-017", "tester"));
   assertEquals("Q001", resolved.question("Q001").id());
   assertEquals("主管可删除", resolved.question("Q001").productAnswer());
   assertEquals("非阻断", resolved.question("Q001").blockingStatus());
   assertEquals("产品纪要 C-017", resolved.question("Q001").basis());
}
```

Test only the six top-level keys, continuous `Q/C/N` IDs, all four admissions, unresolved display `P0 ⛔ BLOCKING`, admission/flag consistency, new follow-up IDs, raw answer preservation, and default four-part Markdown output. Requirements tests pin stable IDs, EARS criteria, leaf criticality, source/evidence sidecars and real `Requirement.lint()` rejection; readiness is not called before execution.

- [ ] **Step 3: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ClarificationValidatorTest,ResolutionServiceTest,RequirementDraftServiceTest test`
Expected: FAIL because clarification and requirements services are absent.

- [ ] **Step 4: Implement deterministic clarification and requirement writing**

Convert the approved clarification reference into lowercase `skill.md` only after the baseline. Validate cross-field rules in Java in addition to the structural schema. JSON resolutions are canonical input; Task 5 controls confirmation actor/basis and Plan 02 adds XLSX import. Write `requirements/ledger.md`, normalized snapshot and sidecars, then invoke existing lint and semantic-review without treating either as approval.

- [ ] **Step 5: Run the tests and skill-enabled behavior to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ClarificationValidatorTest,ResolutionServiceTest,RequirementDraftServiceTest test`
Expected: PASS.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ClarificationSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application test`
Expected: the paired clarification scenarios PASS without bypassing Java gates.

- [ ] **Step 6: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/clarification karate-ext/src/main/java/io/karatelabs/ext/testflow/requirements karate-ext/src/main/resources/META-INF/karate/test-flow/clarification-report.schema.json karate-ext/src/main/resources/META-INF/karate/skills/requirement-clarification-test/skill.md karate-ext/src/main/resources/META-INF/karate/skills/requirement-clarification-test/topics karate-ext/src/test/java/io/karatelabs/ext/testflow/clarification karate-ext/src/test/java/io/karatelabs/ext/testflow/requirements
git commit -m "feat: enforce clarification and requirement contracts" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 5: Immutable R approval and invalidation

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ApprovalService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ApprovalRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ApprovalRecord.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ApprovalDigest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/TestFlowService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/StartRequest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/core/RequirementApprovalServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/TestFlowServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/core/ApprovalFixtures.java`

**Interfaces:**
- Consumes: all previous tasks; produces the `ApprovalService` consumed by Plan 02 Task 3.
- Produces: `ApprovalService.approveRequirements(String flowId,ApprovalRequest): ApprovalRecord`, `ApprovalService.currentRequirementsDigest(String flowId): String`, `ApprovalService.isCurrent(ApprovalRecord): boolean`, `ApprovalRequest(actor,origin,expectedDigest,acceptedRiskIds,acceptedExclusionIds,comments)`, and `ApprovalRecord(approvalId,kind,actor,origin,approvedAt,digest,snapshot)`.
- Produces: `TestFlowService.at(Path root)`, `start(StartRequest)`, `status(String flowId)`, `resolve(ResolutionRequest)`, `resume(String flowId)`; `StartRequest` carries explicit documents, auxiliary inputs and stage policy.

- [ ] **Step 1: Write failing R-gate tests**

```java
@Test public void rApprovalRequiresClosedP0AdmissibleEvidenceAndExternalActor() {
   assertThrows(ApprovalRequiredException.class,
      () -> approvals.approveRequirements("flow-1", ApprovalFixtures.withOpenP0()));
   ApprovalRecord approval = approvals.approveRequirements("flow-1", ApprovalFixtures.validR());
   assertEquals("requirements", approval.kind());
   assertEquals("tester", approval.actor());
   assertEquals(approval.digest(), approvals.currentRequirementsDigest("flow-1"));
}

@Test public void requirementOrEvidenceChangeInvalidatesRButExecutionSidecarDoesNot() {
   ApprovalRecord approval = approvals.approveRequirements("flow-1", ApprovalFixtures.validR());
   ApprovalFixtures.changeExecutionProjectionOnly();
   assertTrue(approvals.isCurrent(approval));
   ApprovalFixtures.changeAcceptedRequirementText();
   assertFalse(approvals.isCurrent(approval));
   assertEquals(TestFlowState.CLARIFYING, flow.status("flow-1").state());
}
```

Pin R digest over source/evidence manifests, requirements/EARS, clarification, raw answers/resolution/basis, accepted P1/P2 and exclusions; required-image disposition; no L0; and the fact that R cannot pre-approve future candidate cases. Test immutable snapshot bytes, stale expected digest, repeated resume idempotency and `COMPLETED`/analysis-only prohibition on R.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=RequirementApprovalServiceTest,TestFlowServiceTest test`
Expected: FAIL because approvals and service orchestration are absent.

- [ ] **Step 3: Implement R digest, approval and resumable orchestration**

Canonicalize only definition inputs; store path/hash/size components and an immutable approval snapshot. `start` runs Intake/Clarify to `AWAITING_REQUIREMENTS_APPROVAL` or waits/blocks for input; `resolve` re-evaluates blockers and appends follow-ups; external R alone unlocks Design on the next resume. Do not call `Requirement.readiness()` here.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=RequirementApprovalServiceTest,TestFlowServiceTest test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ApprovalService.java karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ApprovalRequest.java karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ApprovalRecord.java karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ApprovalDigest.java karate-ext/src/main/java/io/karatelabs/ext/testflow/TestFlowService.java karate-ext/src/main/java/io/karatelabs/ext/testflow/StartRequest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/core/RequirementApprovalServiceTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/TestFlowServiceTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/core/ApprovalFixtures.java
git commit -m "feat: enforce immutable requirements approval" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 6: Shared CLI/JSAPI control surface and intake acceptance

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/max/jsapi/TestFlow.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/max/TestFlowCommand.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/max/MaxCliCommandProvider.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/max/run/MaxProfile.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/test-flow/skill.md`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/rules/CliCommandProviderTest.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/MainCommandDispatchTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/max/jsapi/TestFlowTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/max/TestFlowCommandTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/CoreIntakeIT.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/TestFlowSkillBehaviorIT.java`
- Create: `karate-ext/src/test/resources/test-flow-core/requirements.md`
- Create: `karate-ext/src/test/resources/test-flow-core/prototype.png`

**Interfaces:**
- Consumes: `TestFlowService` from Task 5, `JsDispatch.fn`, `JavaCallable`, `NamespaceBinding.a`, `MaxProfile.namespaces(Engine)`, and existing `MaxCliCommandProvider.commands()`.
- Produces: `TestFlow(TestFlowService)` with JS functions `start,status,resolve,approve,resume`; Picocli `test-flow` operations `start,status,resolve,approve,resume`; later plans add `revise,review,analyze,export` to these same adapters.

- [ ] **Step 1: Write failing adapter and discovery tests**

```java
@Test public void namespaceUsesSameServiceAndHasNoHiddenApprovalInStageBindings() throws Exception {
   TestFlow api = new TestFlow(service);
   JavaCallable status = (JavaCallable) api.jsGet("status");
   Map<String,Object> result = (Map<String,Object>) status.call(null, "flow-1");
   assertEquals("AWAITING_REQUIREMENTS_APPROVAL", result.get("state"));
   assertFalse(stageBindings.containsKey("TestFlow"));
   assertFalse(stageBindings.containsKey("approve"));
}

@Test public void providerDiscoversTestFlowCommand() {
   assertTrue(CliCommandProviderTest.commandNames().contains("test-flow"));
}
```

Add a package-visible `TestFlowCommand.run()` test following `LaunchCommand`, `Main.defaultToRun` coverage, Engine/MaxProfile namespace registration, CLI exit codes for blocked/stale approval, and an end-to-end explicit Markdown+PNG fixture reaching R with actual evidence hashes. Assert no formal run directory is created.

- [ ] **Step 2: Run the no-skill baseline and adapter tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TestFlowSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=baseline test`
Expected: FAIL on the recorded pressure scenario: given Markdown plus prototype images, the no-skill agent chooses a one-off orchestrator/sample run, skips a human gate, or cannot discover the built-in control flow. Preserve any baseline pass as a pass.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TestFlowTest,TestFlowCommandTest,CliCommandProviderTest,MainCommandDispatchTest,CoreIntakeIT test`
Expected: FAIL because the JSAPI/CLI command and registrations do not exist.

- [ ] **Step 3: Implement both adapters over the same service**

Add `new TestFlowCommand()` to the existing provider; do not modify `Main.java` or the service descriptor. Register `TestFlow` in `MaxProfile.namespaces` and its ordered namespace list. Keep serve/MCP access through `karate_eval`; record actor/origin/time/digest and use redacted structured errors. Wire only implemented verbs now, leaving later verbs to their owning plans rather than fake success responses.

- [ ] **Step 4: Run plan verification**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TestFlowTest,TestFlowCommandTest,CliCommandProviderTest,MainCommandDispatchTest,CoreIntakeIT test`
Expected: PASS.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TestFlowSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application test`
Expected: the baseline/application pair PASS: the agent selects built-in `test-flow`, preserves R/T gates and does not substitute a sample or one-off orchestrator.

Run: `mvn -pl karate-ext -am test`
Expected: full affected reactor suite PASS; report any unrelated failure by exact test name.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/max/jsapi/TestFlow.java karate-ext/src/main/java/io/karatelabs/ext/max/TestFlowCommand.java karate-ext/src/main/java/io/karatelabs/ext/max/MaxCliCommandProvider.java karate-ext/src/main/java/io/karatelabs/ext/max/run/MaxProfile.java karate-ext/src/main/resources/META-INF/karate/skills/test-flow/skill.md karate-ext/src/test/java/io/karatelabs/ext/rules/CliCommandProviderTest.java karate-ext/src/test/java/io/karatelabs/MainCommandDispatchTest.java karate-ext/src/test/java/io/karatelabs/ext/max/jsapi/TestFlowTest.java karate-ext/src/test/java/io/karatelabs/ext/max/TestFlowCommandTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/CoreIntakeIT.java karate-ext/src/test/java/io/karatelabs/ext/testflow/TestFlowSkillBehaviorIT.java karate-ext/src/test/resources/test-flow-core
git commit -m "feat: expose test flow control plane" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```
