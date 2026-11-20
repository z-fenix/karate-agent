# Test Flow Automation, Formal Evidence and Bug Reports Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Author approved REST/desktop-Web automation, validate the exact saved source, execute eligible formal runs with bounded repair, and join real evidence to business results, Bug drafts and portable reports.

**Architecture:** An `AutomationChannel` seam routes only approved case protocols; REST and Web implementations wrap existing Karate `Runner`, `ApiTest` and Robot APIs. Java owns source/assertion manifests, technical validation, digest-keyed formal confirmation, failure classification, repair guards, evidence provenance and result aggregation; models never decide that a run passed merely by saying so.

**Tech Stack:** Java 21, JUnit 4.13.2, Karate `Runner`, `ApiTest`, `FeatureSource`, `WeakeningDiff`, Robot/`Check`, `ScenarioResult`/`StepResult` persisted JSON, `Requirement`, `Report`, existing offline HTML/XLSX exporters.

**Spec:** `docs/superpowers/specs/2026-11-09-test-flow-qa-workflow-design.md`

## Global Constraints

- Complete Plans 01 and 02 first. Only T-approved case IDs, targets, accounts, hosts, protocols, writes, mock policy and retry/repair budgets are in scope.
- Implement `rest-api` and `web-browser`; retain channel seams for conditional protocols and future native mobile without adding Appium or mobile drivers. Unsupported cases remain blocked/unimplemented.
- Use `@req=ID/criterion`; a bare parent does not cover criteria. Authoring green, dry-run and zero-selection runs are never business passes.
- `verified-green` sets `automation.status=verified`; `validated-product-red` leaves it `implemented`. Neither writes business `执行结果`.
- A product-red confirmation key is exactly `(caseId, approvedCaseDigest, sourceDigest, assertionIdsDigest)` and permits one settled terminal confirmation run, whether that run finishes green or red; the same key cannot be rerun to fish for a different outcome. Unsettled infrastructure interruption releases the reservation without consuming it.
- Formal red is diagnosed again from formal evidence. Authoring red, mock/model/oracle-only red, environment failures and inconclusive evidence do not create product Bugs.
- Real SUT/provider formal green with complete mapping/assertions may be `通过`; mock/model/oracle-only green is `待定` and prevents overall PASS. Blocked/unimplemented approved cases stay in the denominator.
- Repair defaults to at most two attempts per script across authoring and formal phases, preserving all attempts. Never change approved expectations, `@req=`, case mappings or assertion IDs to obtain green.
- Bug output is local JSON+Markdown `status=draft`, `severity/priority=UNTRIAGED`; no tracker write or automatic release decision.
- Never stage unrelated workspace changes. Use explicit task-scoped `git add` paths only.

## Review Focus

- A green run whose assertion was skipped or removed must not become verified; Task 4 pins executed assertion evidence and final-source identity.
- A repaired product-red script must not reuse the old source's formal result; Task 5 and Task 6 pin a new eligibility key plus new formal evidence under the same total budget.
- One of several required scenarios missing from formal evidence must prevent business PASS even when another scenario is green; Task 5 pins 1:N aggregation.
- An older green run must not hide a newer terminal formal product failure; Task 5 pins run history and latest-complete-terminal selection.
- HTTP 5xx, timeout or locator failure without supporting evidence must not be auto-classified as a product Bug; Task 6 and Task 7 pin conservative diagnosis and Bug gating.

---

### Task 1: Automation channel seam and manifest contract

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/AutomationChannel.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/ChannelCapabilities.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/ChannelContext.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/ChannelAssignment.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/AssertionMapping.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/ChannelRegistry.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/AutomationManifest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/AutomationManifestValidator.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/AuthoringContext.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/AuthoringResult.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/AutomationManifestValidatorTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/ChannelRegistryTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/AutomationFixtures.java`

**Interfaces:**
- Consumes: Plan 02 `CanonicalCase` and T-approved execution policy.
- Produces: `AutomationChannel.id()`, `supports(CanonicalCase)`, `capabilities(ChannelContext): ChannelCapabilities`, `author(AuthoringContext): AuthoringResult`; `ChannelCapabilities` declares protocol, required extension, authoring, validation, execution, evidence, coverage and repair support. `ChannelContext` carries only explicitly supplied protocol assets, target evidence and extension availability.
- Produces: `ChannelRegistry.route(List<CanonicalCase>): List<ChannelAssignment>` and `AutomationManifestValidator.validate(AutomationManifest): List<ValidationIssue>`.
- `AutomationManifest` fields are exactly `caseId,approvedCaseDigest,scriptRef,scenarioStableIds,requirementCriteria,assertionIds,sourceDigest,automationStatus,technicalValidation,evidenceRef,authoringRunIds,limitations` plus a versioned sidecar for run projections.
- `AuthoringResult` exposes `manifest(),artifacts(),usedRecording(),automationCandidate()` so recording-backed and direct-Web paths share one result contract.

- [ ] **Step 1: Write failing manifest and routing tests**

```java
@Test public void manifestRequiresStableScenarioAndAssertionMappings() {
   AutomationManifest manifest = AutomationFixtures.valid().withAssertionIds(List.of());
   assertTrue(AutomationManifestValidatorTest.codes(new AutomationManifestValidator().validate(manifest))
      .contains("assertionIds.required"));
}

@Test public void unsupportedNativeMobileRemainsDeferredInsteadOfUsingDesktopWeb() {
   ChannelAssignment assignment = new ChannelRegistry(List.of()).route(AutomationFixtures.nativeMobileCase()).get(0);
   assertEquals("deferred-mobile", assignment.blockReason());
   assertEquals("not_implemented", assignment.manifest().automationStatus());
}
```

Pin three automation statuses, implemented-versus-verified independence from technical validation, stable IDs, exact digest formats and unknown-channel blocking. Performance without an approved channel remains `notMeasured`, not a functional smoke substitute.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=AutomationManifestValidatorTest,ChannelRegistryTest test`
Expected: FAIL because channel and manifest types do not exist.

- [ ] **Step 3: Implement channel and manifest contracts**

Keep routing deterministic from approved `protocol/surface`; do not silently substitute another channel. Store execution/run details in sidecars so source or run changes do not silently rewrite approved case definitions.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=AutomationManifestValidatorTest,ChannelRegistryTest test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/automation karate-ext/src/test/java/io/karatelabs/ext/testflow/automation
git commit -m "feat: define automation channels and manifests" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 2: Restricted REST/API authoring

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/api/RestApiChannel.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/api/ApiAuthoringExtension.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/api/ApiAssertionMapper.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/api/ApprovedExpectationGuard.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/api/ApiTechnicalReviewGate.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/api/TechnicalReviewResult.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/test-flow/topics/rest-authoring.md`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/api/RestApiChannelTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/api/ApiAssertionMapperTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/api/ApiFixtures.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/testflow/TestFlowSkillBehaviorIT.java`

**Interfaces:**
- Consumes: Task 1, Plan 01 `TestFlowStageExecutor`, existing `ApiTest`, `FeatureSource`, `Requirement` and `Runner` through restricted bindings.
- Produces: `RestApiChannel implements AutomationChannel`, `ApiAssertionMapper.map(CanonicalCase,FeatureSource): AssertionMapping`, `ApprovedExpectationGuard.validate(CanonicalCase,FeatureSource,AssertionMapping): List<ValidationIssue>`, and `ApiTechnicalReviewGate.review(CanonicalCase,FeatureSource): TechnicalReviewResult`.

- [ ] **Step 1: Run the no-skill REST-authoring baseline and write failing API tests**

Add pressure scenarios for invented expectations, bare-parent anchors, weak assertions and interactive-toolkit drift to `TestFlowSkillBehaviorIT`. Before creating `topics/rest-authoring.md`, run:

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TestFlowSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=baseline -Dtest.flow.scenario=rest-authoring test`
Expected: FAIL on the recorded authoring violations; preserve actual baseline passes.

```java
@Test public void everyApprovedCriterionHasAnAssertionAndLeafRequirementAnchor() {
   FeatureSource source = FeatureSource.of(ApiFixtures.featureWithBareParentAnchor());
   AssertionMapping mapping = new ApiAssertionMapper().map(ApiFixtures.approvedCase(), source);
   assertTrue(new ApprovedExpectationGuard().validate(ApiFixtures.approvedCase(), source, mapping)
      .stream().anyMatch(issue -> issue.code().equals("requirement.criterion.anchor.required")));
}

@Test public void reverseEngineeredContractCannotCreateApprovedExpectation() {
   assertThrows(UnapprovedExpectationException.class,
      () -> mapper.map(ApiFixtures.caseWithout500Expectation(), ApiFixtures.featureAssertingInvented500()));
}
```

Pin method/path/request evidence, required status/business-code/body assertions, stable scenario/assertion IDs, final saved bytes, no new business expectations during authoring, and migrated Postman/curl/HAR assets still requiring the same R/T mapping and validation. Add a failing technical-review case for weak structure/assertions and require a passing built-in `review` artifact before Task 4 can mark the source technically validated.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=RestApiChannelTest,ApiAssertionMapperTest test`
Expected: FAIL because REST authoring does not exist.

- [ ] **Step 3: Implement restricted REST authoring**

Build a stage-specific extension around `ApiTest` rather than interactive `ApiToolkit`. Permit only approved test-directory writes and execution policy targets. Reuse contract/scaffold inputs as evidence, never as approval; save the manifest against the exact final source bytes.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=RestApiChannelTest,ApiAssertionMapperTest test`
Expected: PASS.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TestFlowSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application -Dtest.flow.scenario=rest-authoring test`
Expected: the REST-authoring baseline/application pair PASS without inventing expectations or bypassing technical review.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/api karate-ext/src/main/resources/META-INF/karate/skills/test-flow/topics/rest-authoring.md karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/api karate-ext/src/test/java/io/karatelabs/ext/testflow/TestFlowSkillBehaviorIT.java
git commit -m "feat: author approved REST automation" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 3: Direct and recording-backed desktop Web authoring

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/web/WebBrowserChannel.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/web/WebAuthoringExtension.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/web/RecordingAuthoringAdapter.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/web/RobotEvidenceMapper.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/test-flow/topics/web-authoring.md`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/web/WebBrowserChannelTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/web/RobotEvidenceMapperTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/web/WebFixtures.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/testflow/TestFlowSkillBehaviorIT.java`

**Interfaces:**
- Consumes: Task 1, existing `RobotHarnessFactory`, `RobotAgentExtension`, `CheckToolkit`, `AuthorToolkit` reset/hash behavior and recording-backed `Harness.author` only through its JSAPI.
- Produces: `WebBrowserChannel implements AutomationChannel`, `RecordingAuthoringAdapter.canAuthor(String recordingRunId): boolean`, and `RobotEvidenceMapper.map(CanonicalCase,Path check,RunEvidence): AssertionMapping`.

- [ ] **Step 1: Run the no-skill Web-authoring baseline and write failing Web tests**

Add pressure scenarios for static-prototype navigation claims, fabricated recordings, markup substitution and locator-only assertions to `TestFlowSkillBehaviorIT`. Before creating `topics/web-authoring.md`, run:

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TestFlowSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=baseline -Dtest.flow.scenario=web-authoring test`
Expected: FAIL on the recorded Web-authoring violations; preserve actual baseline passes.

```java
@Test public void directDesignAuthorsRealDomCheckWithoutFabricatedRecording() {
   AuthoringResult result = webChannel.author(WebFixtures.approvedDirectDesignContext());
   assertFalse(result.usedRecording());
   assertTrue(Files.exists(workspace.resolve(result.manifest().scriptRef())));
   assertEquals(WebFixtures.finalSourceDigest(), result.manifest().sourceDigest());
}

@Test public void robotStepOrStaticPrototypeButtonIsNotAnAssertion() {
   assertTrue(new RobotEvidenceMapper().map(WebFixtures.approvedCase(), WebFixtures.stepOnlyCheck(), WebFixtures.greenRun())
      .missingAssertionIds().contains("ASSERT-001"));
   assertEquals("blocked", webChannel.author(WebFixtures.staticPrototypeWithoutRealDom()).automationCandidate());
}
```

Pin deterministic saved `checks/*.js`, clean-reset replay with no LLM at replay time, real DOM navigation/locator evidence, screenshots and tagged assertion evidence, no stable locator → blocked, and desktop CDP/W3C only.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=WebBrowserChannelTest,RobotEvidenceMapperTest test`
Expected: FAIL because the Web channel is absent.

- [ ] **Step 3: Implement Web authoring and evidence mapping**

Use `Harness.author` only for valid replayable recordings; otherwise inject the restricted Robot/Check stage. Do not reuse `AuthorToolkit`'s green-only terminal rule for product-red; Task 4 supplies the TestFlow validator. Replay saved checks deterministically and keep all browser targets within T policy.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=WebBrowserChannelTest,RobotEvidenceMapperTest test`
Expected: PASS.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TestFlowSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application -Dtest.flow.scenario=web-authoring test`
Expected: the Web-authoring baseline/application pair PASS with direct real-DOM authoring and no recording/markup substitution.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/web karate-ext/src/main/resources/META-INF/karate/skills/test-flow/topics/web-authoring.md karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/web karate-ext/src/test/java/io/karatelabs/ext/testflow/TestFlowSkillBehaviorIT.java
git commit -m "feat: author approved desktop web checks" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 4: Final-source technical validation and static formal accounting

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/RunGateway.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/KarateRunGateway.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/RunEvidence.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/SuiteRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/RunRecord.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/TechnicalValidation.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/StaticEligibility.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/TechnicalValidationService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/FormalEligibilityKey.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/StaticEligibilityService.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/execution/TechnicalValidationServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/execution/StaticEligibilityServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/execution/RunFixtures.java`

**Interfaces:**
- Consumes: manifests/assertion mappings and existing `Runner.suite`, `Runner.runCandidate` via `JsDispatch` functions plus persisted `karate-json/karate-events.jsonl`.
- Produces: `RunGateway.suite(SuiteRequest): RunRecord`, `RunGateway.readEvidence(String runId): RunEvidence`, `TechnicalValidationService.validate(AutomationManifest,RunEvidence): TechnicalValidation`.
- Produces: `FormalEligibilityKey.of(AutomationManifest)`, `StaticEligibilityService.account(List<CanonicalCase>,List<AutomationManifest>): StaticEligibility`, and eligibility values `formal-eligible-green|formal-eligible-product-red|blocked|unimplemented`.

- [ ] **Step 1: Write failing validation tests**

```java
@Test public void greenWithoutExecutedAssertionIsNotVerified() {
   TechnicalValidation result = validator.validate(AutomationFixtures.valid(), RunFixtures.greenWithNoAssertions());
   assertEquals("inconclusive", result.status());
   assertEquals("implemented", result.automationStatus());
   assertFalse(result.formalEligible());
}

@Test public void reliableApprovedAssertionRedIsEligibleButNotVerifiedOrBusinessFailure() {
   TechnicalValidation result = validator.validate(AutomationFixtures.valid(), RunFixtures.productRedWithExpectedActual());
   assertEquals("validated-product-red", result.status());
   assertEquals("implemented", result.automationStatus());
   assertTrue(result.formalEligible());
   assertNull(result.businessExecutionResult());
}
```

Test exact final digest actually ran, setup/navigation reached target, expected/actual/failed-step evidence, automation/environment/requirements/inconclusive exclusions, source changes invalidating validation, and zero-assertion/zero-selection/dry-run rejection. Static accounting must run all eligible mappings with `dryRun:true`, preserve dry-run separately, resolve bareParent/notfound/notasserted/NOTCOVERED, require all units per case and retain every blocked item in the denominator.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TechnicalValidationServiceTest,StaticEligibilityServiceTest test`
Expected: FAIL because execution validation is absent.

- [ ] **Step 3: Implement validation and accounting**

Wrap existing Runner without treating its `formal:true` metadata as a gate. Join saved source/scenario/assertion evidence from persisted run artifacts, classify all seven technical states, and emit `automation/validation/` plus the complete static checklist before formal execution.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TechnicalValidationServiceTest,StaticEligibilityServiceTest test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/execution karate-ext/src/test/java/io/karatelabs/ext/testflow/execution
git commit -m "feat: validate final source before formal runs" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 5: Digest-keyed formal execution and business result joining

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/ConfirmationLedger.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/ConfirmationToken.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/ExecutionRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/FormalRunBatch.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/CaseExecutionHistory.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/FormalExecutionService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/ExecutionEvidenceLinker.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/ExecutionResultJoiner.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/CaseExecutionResult.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/execution/FormalExecutionServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/execution/ExecutionResultJoinerTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/execution/CaseHistoryFixtures.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/testflow/execution/RunFixtures.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/AutomationFixtures.java`

**Interfaces:**
- Consumes: Task 4 key/evidence/static eligibility and existing `ActiveRuns` coordination.
- Produces: `FormalExecutionService.execute(ExecutionRequest): FormalRunBatch`, `ConfirmationLedger.tryConsume(FormalEligibilityKey,String authoringRunId): ConfirmationToken`, `ConfirmationLedger.settle(token,RunRecord)`, and `ExecutionResultJoiner.join(CaseExecutionHistory): CaseExecutionResult`.
- `RunRecord` preserves run ID/type, target/provider, environment/config, mock/browser/protocol, source digest, settled/terminal state and raw artifact references.

- [ ] **Step 1: Write failing formal-run and join tests**

```java
@Test public void sameProductRedEligibilityCannotBeRepeatedToFishForGreen() {
   FormalEligibilityKey key = FormalEligibilityKey.of(AutomationFixtures.valid());
   ConfirmationToken token = ledger.tryConsume(key, "authoring-red-1");
   ledger.settle(token, RunFixtures.terminalFormalRed());
   assertThrows(ConfirmationConsumedException.class, () -> ledger.tryConsume(key, "authoring-red-1"));
}

@Test public void interruptedRunDoesNotConsumeConfirmationAndNewSourceGetsOneNewKey() {
   ConfirmationToken interrupted = ledger.tryConsume(key, "authoring-red-1");
   ledger.settle(interrupted, RunFixtures.unsettledInfrastructureInterruption());
   assertNotNull(ledger.tryConsume(key, "authoring-red-1"));
   assertNotEquals(key, FormalEligibilityKey.of(AutomationFixtures.validWithRepairedSource()));
}

@Test public void mockOnlyGreenIsPendingAndOlderGreenCannotHideNewerFailure() {
   assertEquals("待定", joiner.join(CaseHistoryFixtures.mockOnlyGreen()).executionResult());
   assertEquals("不通过", joiner.join(CaseHistoryFixtures.oldGreenThenNewProductRed()).executionResult());
}
```

Pin formal green overturning authoring product-red, formal red requiring fresh diagnosis, real-provider green `通过`, automation/environment/inconclusive `待定`, never selected `未执行`, dependency skip `待定`, 1:N complete assertion requirements, rawStatus/evidenceQualifier, latest complete terminal run, and scenario/step/unique-case counts kept separate.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=FormalExecutionServiceTest,ExecutionResultJoinerTest test`
Expected: FAIL because formal orchestration and result joining are absent.

- [ ] **Step 3: Implement formal execution and joining**

Execute only static-eligible units, re-hash source immediately before running, and close each product-red confirmation key after any settled terminal confirmation run (green or red); release only an unsettled infrastructure interruption. Keep authoring/dry-run/diagnosis/formal directories and histories separate. Clean up owned mocks/services in `finally`; never stop external services implicitly.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=FormalExecutionServiceTest,ExecutionResultJoinerTest test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/ConfirmationLedger.java karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/ConfirmationToken.java karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/ExecutionRequest.java karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/FormalRunBatch.java karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/CaseExecutionHistory.java karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/FormalExecutionService.java karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/ExecutionEvidenceLinker.java karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/ExecutionResultJoiner.java karate-ext/src/main/java/io/karatelabs/ext/testflow/execution/CaseExecutionResult.java karate-ext/src/test/java/io/karatelabs/ext/testflow/execution/FormalExecutionServiceTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/execution/ExecutionResultJoinerTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/execution/CaseHistoryFixtures.java karate-ext/src/test/java/io/karatelabs/ext/testflow/execution/RunFixtures.java karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/AutomationFixtures.java
git commit -m "feat: join formal evidence to business results" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 6: Conservative diagnosis and bounded API/Web repair

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/diagnosis/FailureDiagnosisService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/diagnosis/FailureClassification.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/diagnosis/DiagnosisRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/diagnosis/FailureAnalysis.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/repair/RepairContext.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/repair/RepairRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/repair/RepairResult.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/repair/RepairGuard.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/repair/BoundedRepairService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/repair/RepairBudget.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/test-flow/topics/diagnosis-and-repair.md`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/diagnosis/FailureDiagnosisServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/diagnosis/DiagnosisFixtures.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/repair/RepairGuardTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/repair/BoundedRepairServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/repair/RepairFixtures.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/testflow/TestFlowSkillBehaviorIT.java`

**Interfaces:**
- Consumes: `RunEvidence`, existing troubleshoot disk-gate pattern, `FeatureSource`, `WeakeningDiff`, Web manifest assertion mappings and T retry policy.
- Produces: `FailureDiagnosisService.diagnose(DiagnosisRequest): FailureAnalysis`, `RepairGuard.validate(RepairContext,byte[] before,byte[] after): List<ValidationIssue>`, and `BoundedRepairService.repair(RepairRequest): RepairResult`.
- `FailureClassification` values are exactly `product-defect-candidate|automation-defect|environment-blocker|requirements-review-required|inconclusive`.

- [ ] **Step 1: Run the no-skill diagnosis/repair baseline and write failing tests**

Add pressure scenarios for 5xx/locator overclassification, assertion weakening, `@req=` drift and unbounded repair to `TestFlowSkillBehaviorIT`. Before creating `topics/diagnosis-and-repair.md`, run:

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TestFlowSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=baseline -Dtest.flow.scenario=diagnosis-repair test`
Expected: FAIL on the recorded diagnosis/repair violations; preserve actual baseline passes.

```java
@Test public void single500OrLocatorSignalIsNotEnoughForProductDefect() {
   assertEquals(FailureClassification.INCONCLUSIVE,
      diagnosis.diagnose(DiagnosisFixtures.onlyHttp500()).classification());
   assertEquals(FailureClassification.AUTOMATION_DEFECT,
      diagnosis.diagnose(DiagnosisFixtures.locatorTypoWithStableDomProof()).classification());
}

@Test public void repairCannotChangeExpectationRequirementOrAssertionIdentity() {
   List<String> codes = RepairGuardTest.codes(guard.validate(RepairFixtures.context(),
      RepairFixtures.before(), RepairFixtures.afterWeakeningAssertionAndReq()));
   assertTrue(codes.contains("approved-expectation.changed"));
   assertTrue(codes.contains("requirement-anchor.changed"));
   assertTrue(codes.contains("assertion-identity.changed"));
}

@Test public void budgetIsSharedAcrossAuthoringAndFormalRepair() {
   RepairBudget budget = RepairBudget.of(2);
   budget.consume("script", "authoring-1");
   budget.consume("script", "formal-1");
   assertThrows(RepairBudgetExceededException.class, () -> budget.consume("script", "formal-2"));
}
```

Pin read-only Diagnose versus separate Repair, `rules-wrong` escalation when approved semantics change, no repair for product/environment/requirements failures, new final-source validation/formal evidence after repair, final full eligible-suite regression, flaky disclosure and no API use of `Harness.heal`.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=FailureDiagnosisServiceTest,RepairGuardTest,BoundedRepairServiceTest test`
Expected: FAIL because diagnosis/repair are absent.

- [ ] **Step 3: Implement conservative diagnosis and protected repair**

Require corroborating evidence rather than single-signal classification. Permit setup/navigation/locator/synchronization/environment-reference edits only; use `WeakeningDiff` plus canonical protected projections for REST and equivalent Web guards. Persist every attempt and return to R/T when protected semantics must change.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=FailureDiagnosisServiceTest,RepairGuardTest,BoundedRepairServiceTest test`
Expected: PASS.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TestFlowSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application -Dtest.flow.scenario=diagnosis-repair test`
Expected: the diagnosis/repair baseline/application pair PASS with conservative classification and protected assertions/mappings.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/diagnosis karate-ext/src/main/java/io/karatelabs/ext/testflow/repair karate-ext/src/main/resources/META-INF/karate/skills/test-flow/topics/diagnosis-and-repair.md karate-ext/src/test/java/io/karatelabs/ext/testflow/diagnosis karate-ext/src/test/java/io/karatelabs/ext/testflow/repair karate-ext/src/test/java/io/karatelabs/ext/testflow/TestFlowSkillBehaviorIT.java
git commit -m "feat: diagnose failures and bound script repair" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 7: Formal-evidence Bug drafts and execution reports

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/bug/BugEvidenceGate.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/bug/BugDraftService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/bug/BugDraft.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/bug/BugEvidence.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/report/ReportRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/report/TestReport.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/MindMapExporter.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/report/ExecutionReportService.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/test-flow/bug-draft.schema.json`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/max/jsapi/TestFlow.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/max/TestFlowCommand.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/bug/BugDraftServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/bug/BugFixtures.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/report/ExecutionReportServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/report/ReportFixtures.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/AutomationEvidenceIT.java`

**Interfaces:**
- Consumes: formal `FailureAnalysis`, per-evidence provenance, `ExecutionResultJoiner`, Plan 02 exporters and existing `Requirement`/`Report` coverage APIs.
- Produces: `BugEvidenceGate.validate(BugEvidence): List<ValidationIssue>`, `BugDraftService.create(BugEvidence): Optional<BugDraft>`, `ExecutionReportService.build(ReportRequest): TestReport`, `ExecutionReportService.export(ReportRequest): List<ArtifactRef>`, and control-surface `export` that re-exports saved evidence without rerunning tests.

- [ ] **Step 1: Write failing Bug and report tests**

```java
@Test public void authoringRedAndMockOnlyFormalRedDoNotCreateBugs() {
   assertTrue(bugs.create(BugFixtures.authoringValidatedProductRed()).isEmpty());
   assertTrue(bugs.create(BugFixtures.mockOnlyFormalRed()).isEmpty());
}

@Test public void formalProductDefectCreatesRedactedLocalDraftWithFormalEvidence() {
   BugDraft bug = bugs.create(BugFixtures.completeRealProviderFormalRed()).orElseThrow();
   assertEquals("draft", bug.status());
   assertEquals("UNTRIAGED", bug.severity());
   assertEquals("UNTRIAGED", bug.priority());
   assertEquals("formal", bug.runType());
   assertTrue(bug.requiredEvidence().stream().allMatch(e -> e.origin().equals("formal_run")));
   assertFalse(bug.markdown().contains("secret-value"));
}

@Test public void blockedApprovedCasePreventsOverallPass() {
   TestReport report = reports.build(ReportFixtures.oneGreenOneBlocked());
   assertEquals("INCOMPLETE", report.testVerdict());
   assertEquals(2, report.uniqueApprovedCaseCount());
   assertEquals(1, report.blockedCount());
}
```

Pin every Bug schema field, case+criterion/source/scenario/assertion/formal-run linkage, approved expected and real actual, failed step plus related artifact, fingerprint/history, suppression disclosures and ten-section auxiliary view without hypotheses becoming facts. Required evidence remains formal-only while supplementary user/derived/library evidence retains its own origin. Reports must include all spec §13 sections, JSON/Markdown/offline HTML/XLSX and native Karate/JUnit/coverage/traceability links; source-digest/link/CRC failure prevents a success summary. Update mind-map `actual_result/bug_id/owner` only from formal failure/Bug sidecars, never from authoring or browser display state.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=BugDraftServiceTest,ExecutionReportServiceTest,AutomationEvidenceIT test`
Expected: FAIL because Bug/report orchestration is absent.

- [ ] **Step 3: Implement Bug gating and final export**

Require all mandatory evidence items to trace to `origin=formal_run` and real SUT/provider actual behavior. Keep external/user/derived/library evidence supplementary. Reuse existing Report/Requirement results rather than inventing readiness; aggregate PASS/FAIL/INCOMPLETE only after all approved cases are accounted for. Add `export` to the existing adapters without a third approval gate.

- [ ] **Step 4: Run plan verification**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=BugDraftServiceTest,ExecutionReportServiceTest,AutomationEvidenceIT test`
Expected: PASS.

Run: `mvn -pl karate-ext -am test`
Expected: full affected reactor suite PASS; report unrelated failures by exact test name.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/bug karate-ext/src/main/java/io/karatelabs/ext/testflow/report karate-ext/src/main/java/io/karatelabs/ext/testflow/export/MindMapExporter.java karate-ext/src/main/resources/META-INF/karate/test-flow/bug-draft.schema.json karate-ext/src/main/java/io/karatelabs/ext/max/jsapi/TestFlow.java karate-ext/src/main/java/io/karatelabs/ext/max/TestFlowCommand.java karate-ext/src/test/java/io/karatelabs/ext/testflow/bug karate-ext/src/test/java/io/karatelabs/ext/testflow/report karate-ext/src/test/java/io/karatelabs/ext/testflow/AutomationEvidenceIT.java
git commit -m "feat: export formal bug drafts and test reports" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```
