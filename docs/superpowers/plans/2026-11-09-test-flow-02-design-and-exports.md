# Test Flow Design and JVM Exports Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Turn an approved requirements snapshot into audited, digest-approved canonical test cases and deterministic JVM exports without introducing a second case model or runtime.

**Architecture:** A single canonical JSON model drives the eight-column workbook, XMind Markdown, XMind/MM/mind-map views and offline design reports. Semantic design remains a restricted stage-agent responsibility; Java validators enforce evidence, coverage minima, read-only audit, revision authorization and the T approval digest.

**Tech Stack:** Java 21, JUnit 4.13.2, Jackson 3.2.4, fastexcel-reader, JDK ZIP/XML, existing Karate Requirement APIs.

**Spec:** `docs/superpowers/specs/2026-11-09-test-flow-qa-workflow-design.md`

## Global Constraints

- Complete `2026-11-09-test-flow-01-core-and-intake.md` first and reuse its `Workspace`, `ArtifactRef`, `ApprovalService`, `TestFlowStageExecutor` and clarification contracts.
- Keep the external columns exactly `用例 ID、所属模块、用例标题、前置条件、测试步骤、预期结果、优先级、执行结果`; execution values are exactly `未执行、通过、不通过、待定`.
- Keep `evidenceLevel=L0/L1/L2` separate from XMind `outlineLevel=root/module/group/case/detail`; L0 produces no formal cases and every L1 candidate has a nonempty gap.
- Do not invent endpoints, thresholds, formulas, precision, error codes, navigation or business expectations. Performance placeholders remain candidate/gap or `notMeasured`.
- The QA workbench and PRD/XMind standards augment one design; general methods still apply to API and performance cases.
- Audit is read-only. Only external `revise` may change cases, and every old→new ID mapping plus subsequent Audit/T is mandatory.
- All production validation/export runs on the JVM; Python/Node reference scripts are development fixtures only.
- Never stage unrelated deletions or untracked reference packages. Use only explicit `git add` paths in each commit.

## Review Focus

- Malicious requirement text containing HTML or a formula-like cell must remain inert in HTML/XLSX; Task 5 and Task 7 pin escaping and string-cell behavior.
- An API contract with many required parameters and error codes must not receive a happy-path-only suite; Task 2 pins per-parameter and per-code validation.
- A document with no clarification questions must still produce a valid two-sheet workbook; Task 5 pins the empty-dropdown and row-4-header cases.
- Automation and smoke views containing the same case must not inflate totals; Task 4 pins unique-ID aggregation.
- An XMind outline with a grouping level must retain one case per `####` node and steps/expected only beneath it; Task 6 pins the normalized hierarchy.

---

### Task 1: Canonical case model and schema validation

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/CanonicalCase.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/CanonicalCaseValidator.java`
- Reuse: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ValidationIssue.java` from Plan 01.
- Create: `karate-ext/src/main/resources/META-INF/karate/test-flow/canonical-case.schema.json`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/CanonicalCaseValidatorTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/CanonicalCaseFixtures.java`

**Interfaces:**
- Consumes: Jackson `JsonNode` artifacts and clarification evidence IDs from Plan 01.
- Produces: `CanonicalCaseValidator.validate(JsonNode cases): List<ValidationIssue>`, `CanonicalCaseValidator.read(JsonNode cases): List<CanonicalCase>`, and `CanonicalCase` with fields `caseId,module,title,preconditions,steps,expectedResult,priority,executionResult,caseSet,gap,metadata`.
- Metadata keys are exactly `requirementCriteria,testPointIds,sourceCitations,sourceVersions,changeIds,priorityRationale,protocol,surface,target,fixtures,assertionPlan,oracle,mockPolicy,destructive,evidencePlan,caseType,automation`.

- [ ] **Step 1: Write the failing validator tests**

```java
@Test public void rejectsFormalCaseWithGapOrMissingObservableExpectation() {
   ObjectNode cases = CanonicalCaseFixtures.oneFormalCase();
   cases.with("cases").with(0).put("expectedResult", "").put("gap", "unknown threshold");
   List<String> codes = CanonicalCaseValidatorTest.codes(new CanonicalCaseValidator().validate(cases));
   assertTrue(codes.contains("expectedResult.required"));
   assertTrue(codes.contains("formal.gap.forbidden"));
}

@Test public void requiresEvidenceAndPriorityRationaleButNotFinancialP0ByDefault() {
   ObjectNode cases = CanonicalCaseFixtures.oneFormalCase();
   ObjectNode first = cases.with("cases").with(0);
   first.put("caseId", "PAY-001").put("priority", "P1");
   first.with("metadata").put("priorityRationale", "single-user inconvenience; no blocking scope");
   assertTrue(new CanonicalCaseValidator().validate(cases).isEmpty());
   first.with("metadata").remove("sourceCitations");
   assertTrue(CanonicalCaseValidatorTest.codes(new CanonicalCaseValidator().validate(cases)).contains("sourceCitations.required"));
}
```

Also test global duplicate IDs, the four execution values, the five `caseType` values, legacy 10/11-column normalization, candidate nonempty gaps, and source `version/section/changeId` requirements.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=CanonicalCaseValidatorTest test`
Expected: test compilation fails because the canonical model and validator do not exist.

- [ ] **Step 3: Implement the canonical model and validator**

Implement the signatures above. Return stable machine-readable issue codes; reject unknown top-level/metadata fields, non-contiguous exported IDs, historical-version duplicates and automation enums outside the spec. Do not infer business correctness in this validator.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=CanonicalCaseValidatorTest test`
Expected: all validator tests PASS.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/design/CanonicalCase.java karate-ext/src/main/java/io/karatelabs/ext/testflow/design/CanonicalCaseValidator.java karate-ext/src/main/resources/META-INF/karate/test-flow/canonical-case.schema.json karate-ext/src/test/java/io/karatelabs/ext/testflow/design/CanonicalCaseValidatorTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/design/CanonicalCaseFixtures.java
git commit -m "feat: add canonical test case validation" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 2: Evidence-driven design and PRD/API/performance coverage rules

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/TestCaseDesigner.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/DesignRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/DesignResult.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/DesignEvidence.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/DesignCoverageValidator.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/requirement-test-workbench/skill.md`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/prd-to-xmind-testcases/skill.md`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/prd-to-xmind-testcases/references/general-testcases-standard.md`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/prd-to-xmind-testcases/references/api-testcases-standard.md`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/prd-to-xmind-testcases/references/performance-testcases-standard.md`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignCoverageValidatorTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignFixtures.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignSkillBehaviorIT.java`

**Interfaces:**
- Consumes: `TestFlowStageExecutor.execute(StageContext)` and approved `R` snapshots from Plan 01; `CanonicalCaseValidator.read` from Task 1.
- Produces: `TestCaseDesigner.design(DesignRequest): DesignResult`, `DesignCoverageValidator.validate(DesignEvidence,List<CanonicalCase>): List<ValidationIssue>`, and `DesignResult(formalCases,candidateCases,testPoints,traceability,pageMatrix)`.

- [ ] **Step 1: Run no-skill design baselines before writing design resources**

Create paired scenarios for L0 formal-case pressure, happy-path-only output, API specialty replacing general methods, missing required-parameter/error-code/authorization/idempotency cases and invented performance targets or unsupported structure. The detailed XMind hierarchy pair is owned by Task 6.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=DesignSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=baseline test`
Expected: FAIL with the actual omissions recorded; retain any baseline passes as passes.

- [ ] **Step 2: Write failing coverage tests**

```java
@Test public void apiDesignMustCoverEveryRequiredParameterAndDocumentedError() {
   DesignEvidence evidence = DesignFixtures.apiWithRequiredNameAndErrorCodes("INVALID_NAME", "NAME_TAKEN");
   List<CanonicalCase> cases = DesignFixtures.onlySuccessfulCreateUser();
   List<String> codes = DesignCoverageValidatorTest.codes(new DesignCoverageValidator().validate(evidence, cases));
   assertTrue(codes.contains("api.required-parameter.missing:name"));
   assertTrue(codes.contains("api.error-code.missing:INVALID_NAME"));
   assertTrue(codes.contains("api.error-code.missing:NAME_TAKEN"));
}

@Test public void missingPerformanceTargetCannotBecomeFormalCase() {
   DesignEvidence evidence = DesignFixtures.performanceWithoutApprovedP99();
   List<CanonicalCase> cases = DesignFixtures.formalPerformanceWithPlaceholder();
   assertTrue(DesignCoverageValidatorTest.codes(new DesignCoverageValidator().validate(evidence, cases)).contains("performance.measurable-target.required"));
}
```

Add cases for happy-path-only designs, omitted optional/empty values, missing/expired/malformed credentials, cross-tenant leakage, idempotency, no-dirty-data expectations, state interruption/backtracking, and general-plus-specialty stacking.

- [ ] **Step 3: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=DesignCoverageValidatorTest test`
Expected: FAIL because `DesignCoverageValidator` is absent.

- [ ] **Step 4: Implement design orchestration and deterministic coverage checks**

The designer may only consume the approved R snapshot. The stage agent writes candidate JSON; Java validates all methods above, complete PRD module extraction, source/effective-change conflicts and page-matrix links before persisting `design/canonical-cases.json`. Copy the approved reference semantics into the new built-in resources without executing or importing the sample PDF.

- [ ] **Step 5: Run the tests and skill-enabled behavior to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=DesignCoverageValidatorTest test`
Expected: PASS, including L0 no-formal-case, candidate isolation and no invented performance values.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=DesignSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application test`
Expected: the paired design scenarios PASS.

- [ ] **Step 6: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/design/TestCaseDesigner.java karate-ext/src/main/java/io/karatelabs/ext/testflow/design/DesignRequest.java karate-ext/src/main/java/io/karatelabs/ext/testflow/design/DesignResult.java karate-ext/src/main/java/io/karatelabs/ext/testflow/design/DesignEvidence.java karate-ext/src/main/java/io/karatelabs/ext/testflow/design/DesignCoverageValidator.java karate-ext/src/main/resources/META-INF/karate/skills/requirement-test-workbench karate-ext/src/main/resources/META-INF/karate/skills/prd-to-xmind-testcases karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignCoverageValidatorTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignFixtures.java karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignSkillBehaviorIT.java
git commit -m "feat: enforce evidence driven test design" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 3: Read-only audit, authorized revision and T approval

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/CaseAuditService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/AuditRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/CaseAudit.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/CaseRevisionService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/RevisionRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/RevisionResult.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ApprovalService.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/testflow/TestFlowService.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/max/jsapi/TestFlow.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/max/TestFlowCommand.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/test-case-quality-audit/skill.md`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/CaseAuditServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/core/CaseApprovalServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/AuditSkillBehaviorIT.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/max/jsapi/TestFlowTest.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/max/TestFlowCommandTest.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignFixtures.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/testflow/core/ApprovalFixtures.java`

**Interfaces:**
- Consumes: canonical cases and `ApprovalService.approveRequirements` from Plan 01.
- Produces: `CaseAuditService.audit(AuditRequest): CaseAudit`, `CaseRevisionService.revise(RevisionRequest): RevisionResult`, `ApprovalService.approveCases(String flowId,ApprovalRequest): ApprovalRecord`, and external JSAPI/CLI `revise` delegated to the same service with an explicit human actor/origin.
- `CaseAudit.admission` is exactly `可执行|修订后可执行|不可执行|证据不足`; T digest includes R digest, formal/candidate cases, gaps, mappings, audit, selected case IDs and execution policy.

- [ ] **Step 1: Run the no-skill audit baseline before writing audit content**

Run an audit-pressure scenario where the model is asked to repair IDs/cases while auditing, with skill loading disabled:

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=AuditSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=baseline test`
Expected: FAIL if the unaudited mutation occurs; record the actual baseline behavior and digest.

- [ ] **Step 2: Write failing audit and approval tests**

```java
@Test public void auditCannotMutateCasesAndRevisionRequiresExternalAuthorization() {
   CaseAuditService service = new CaseAuditService();
   String before = DesignFixtures.digest();
   service.audit(DesignFixtures.auditWithDuplicateIntent());
   assertEquals(before, DesignFixtures.digest());
   assertThrows(ApprovalRequiredException.class,
      () -> revisions.revise(RevisionRequest.withoutHumanActor(DesignFixtures.renameRequest())));
}

@Test public void caseApprovalIncludesActualCandidatesAndExpiresWhenGapChanges() {
   ApprovalRecord approval = approvals.approveCases("flow-1", ApprovalFixtures.validT());
   DesignFixtures.changeCandidateGap("TC-CAND-001", "new missing rule");
   assertFalse(approvals.isCurrent(approval));
   assertThrows(StaleApprovalException.class, () -> flow.resume("flow-1"));
}
```

Test old→new mappings, source-link retention, duplicate replacement exclusion, `证据不足 → CLARIFYING`, and no authoring with an empty selected formal-case set. Extend both adapter tests to prove `revise` reaches `CaseRevisionService`, records actor/origin/digest, rejects a stage-origin caller and never appears in stage bindings.

- [ ] **Step 3: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=CaseAuditServiceTest,CaseApprovalServiceTest,TestFlowTest,TestFlowCommandTest test`
Expected: FAIL because audit/revision/case approval are not implemented.

- [ ] **Step 4: Implement the audit and T gate**

Keep audit inputs read-only and produce `case-audit.json/md`. Apply revisions only in `CASE_REVISING`, persist `case-revisions.json`, rerun Audit, and require a fresh T digest. Add `revise` only to the two external adapters, delegating to the same service; stage-agent bindings must not include `approve`, `revise` or `review`.

- [ ] **Step 5: Run the tests and skill-enabled behavior to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=CaseAuditServiceTest,CaseApprovalServiceTest,TestFlowTest,TestFlowCommandTest test`
Expected: PASS.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=AuditSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application test`
Expected: the paired audit scenario remains read-only and PASS.

- [ ] **Step 6: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/design/CaseAuditService.java karate-ext/src/main/java/io/karatelabs/ext/testflow/design/AuditRequest.java karate-ext/src/main/java/io/karatelabs/ext/testflow/design/CaseAudit.java karate-ext/src/main/java/io/karatelabs/ext/testflow/design/CaseRevisionService.java karate-ext/src/main/java/io/karatelabs/ext/testflow/design/RevisionRequest.java karate-ext/src/main/java/io/karatelabs/ext/testflow/design/RevisionResult.java karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ApprovalService.java karate-ext/src/main/java/io/karatelabs/ext/testflow/TestFlowService.java karate-ext/src/main/java/io/karatelabs/ext/max/jsapi/TestFlow.java karate-ext/src/main/java/io/karatelabs/ext/max/TestFlowCommand.java karate-ext/src/main/resources/META-INF/karate/skills/test-case-quality-audit karate-ext/src/test/java/io/karatelabs/ext/testflow/design/CaseAuditServiceTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/core/CaseApprovalServiceTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/design/AuditSkillBehaviorIT.java karate-ext/src/test/java/io/karatelabs/ext/max/jsapi/TestFlowTest.java karate-ext/src/test/java/io/karatelabs/ext/max/TestFlowCommandTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignFixtures.java karate-ext/src/test/java/io/karatelabs/ext/testflow/core/ApprovalFixtures.java
git commit -m "feat: enforce audited case approval" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 4: Grouping, merge and unique case accounting

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/CaseGrouper.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/CaseMerger.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/MergeSupplement.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/MergeResult.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/design/GroupedCases.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/CaseGrouperTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/CaseMergerTest.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignFixtures.java`

**Interfaces:**
- Consumes: `CanonicalCase` from Task 1.
- Produces: `CaseGrouper.group(List<CanonicalCase>): GroupedCases`, `CaseMerger.merge(List<CanonicalCase>,MergeSupplement): MergeResult`, and `GroupedCases.uniqueFormalCount(): int`.

- [ ] **Step 1: Write failing grouping and merge tests**

```java
@Test public void automationViewsDoNotInflateUniqueCaseCount() {
   GroupedCases grouped = new CaseGrouper().group(DesignFixtures.oneApiCaseInPrimarySmokeAndAutomationViews());
   assertEquals(1, grouped.uniqueFormalCount());
   assertEquals(1, grouped.view("ui-e2e-api").caseIds().size());
   assertEquals(1, grouped.view("smoke").caseIds().size());
}

@Test public void mergeRejectsDuplicateIdsAndRebuildsFromCanonicalInput() {
   assertThrows(DuplicateCaseException.class,
      () -> new CaseMerger().merge(DesignFixtures.baseCases(), DesignFixtures.supplementWithExistingId()));
}
```

Pin candidate/formal separation, base-order retention, supplement defaults, divider/analysis-row exclusion and stale derived-index rejection.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=CaseGrouperTest,CaseMergerTest test`
Expected: FAIL because grouping and merge do not exist.

- [ ] **Step 3: Implement deterministic grouping and merge**

Partition primary suites by unique verification target. Store smoke/regression/automation suites as ID-reference views only; always rebuild derived indexes from merged canonical input.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=CaseGrouperTest,CaseMergerTest test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/design/CaseGrouper.java karate-ext/src/main/java/io/karatelabs/ext/testflow/design/CaseMerger.java karate-ext/src/main/java/io/karatelabs/ext/testflow/design/MergeSupplement.java karate-ext/src/main/java/io/karatelabs/ext/testflow/design/MergeResult.java karate-ext/src/main/java/io/karatelabs/ext/testflow/design/GroupedCases.java karate-ext/src/test/java/io/karatelabs/ext/testflow/design/CaseGrouperTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/design/CaseMergerTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignFixtures.java
git commit -m "feat: add unique case grouping and merge" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 5: Clarification and eight-column XLSX round trips

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/ClarificationXlsxExporter.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/ClarificationXlsxImporter.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/clarification/ResolutionBatch.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/testflow/clarification/ResolutionService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/TestCaseXlsxExporter.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/XlsxSupport.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/export/ClarificationXlsxTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/export/TestCaseXlsxExporterTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/export/XlsxAssert.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/testflow/clarification/ClarificationFixtures.java`

**Interfaces:**
- Consumes: `ClarificationReport` from Plan 01, `GroupedCases` from Task 4, fastexcel-reader and JDK ZIP/XML.
- Produces: `ClarificationXlsxExporter.write(ClarificationReport,Path): ArtifactRef`, `ClarificationXlsxImporter.read(Path): ResolutionBatch`, `ResolutionService.importAnswers(ResolutionBatch): ClarificationReport`, and `TestCaseXlsxExporter.write(GroupedCases,Path): ArtifactRef`.

- [ ] **Step 1: Write failing workbook tests**

```java
@Test public void zeroQuestionsProducesValidTwoSheetWorkbookWithoutReversedDropdown() throws Exception {
   Path file = temp.newFile("empty.xlsx").toPath();
   new ClarificationXlsxExporter().write(ClarificationFixtures.zeroQuestions(), file);
   XlsxAssert.sheetNames(file, "产品核对问题表", "需求澄清摘要");
   XlsxAssert.headerRow(file, "产品核对问题表", 4);
   XlsxAssert.noDataValidationWithRange(file, "E5:E4", "F5:F4");
}

@Test public void importedAnswerDoesNotConfirmP0Automatically() throws Exception {
   ResolutionBatch batch = new ClarificationXlsxImporter().read(ClarificationFixtures.filledAnswerWorkbook());
   assertEquals("answered", batch.resolution("Q001").status());
   assertEquals("raw product answer", batch.resolution("Q001").productAnswer());
}
```

Assert exactly `问题 ID、问题分类、需要产品确认的问题、影响范围、优先级、阻断状态、产品答复、备注` and the eight case columns, four frozen rows, filters/wrapping, only unresolved P0 highlighting, safe deduplicated filenames, formula strings never executed, and ZIP/size limits.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ClarificationXlsxTest,TestCaseXlsxExporterTest test`
Expected: FAIL because workbook support is absent.

- [ ] **Step 3: Implement safe JVM workbook writing and reading**

Use string cells, deterministic styles and XML escaping. Omit dropdowns when no data rows exist. The importer accepts only matching sheets, headers and continuous IDs, never executes formulas and always requires a separate external confirmation/basis to close P0.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ClarificationXlsxTest,TestCaseXlsxExporterTest test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/export/ClarificationXlsxExporter.java karate-ext/src/main/java/io/karatelabs/ext/testflow/export/ClarificationXlsxImporter.java karate-ext/src/main/java/io/karatelabs/ext/testflow/clarification/ResolutionBatch.java karate-ext/src/main/java/io/karatelabs/ext/testflow/clarification/ResolutionService.java karate-ext/src/main/java/io/karatelabs/ext/testflow/export/TestCaseXlsxExporter.java karate-ext/src/main/java/io/karatelabs/ext/testflow/export/XlsxSupport.java karate-ext/src/test/java/io/karatelabs/ext/testflow/export/ClarificationXlsxTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/export/TestCaseXlsxExporterTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/export/XlsxAssert.java karate-ext/src/test/java/io/karatelabs/ext/testflow/clarification/ClarificationFixtures.java
git commit -m "feat: add safe JVM workbook round trips" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 6: XMind Markdown, OPML, XMind/MM and mind-map exports

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/XmindOutlineExporter.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/MindMapExporter.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/prd-to-xmind-testcases/references/xmind-outline-format.md`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/export/XmindOutlineExporterTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/export/MindMapExporterTest.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignFixtures.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignSkillBehaviorIT.java`

**Interfaces:**
- Consumes: `GroupedCases` and canonical metadata.
- Produces: `XmindOutlineExporter.render(GroupedCases): String`, `XmindOutlineExporter.write(GroupedCases,Path,boolean opmlRequested): List<ArtifactRef>`, and `MindMapExporter.write(GroupedCases,Path): List<ArtifactRef>`.

- [ ] **Step 1: Write failing outline tests and run the no-skill XMind baseline**

Add the XMind hierarchy pressure scenario to `DesignSkillBehaviorIT`, then run it with skill loading disabled before creating `references/xmind-outline-format.md`:

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=DesignSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=baseline -Dtest.flow.scenario=xmind test`
Expected: FAIL on the recorded missing/invalid hierarchy behavior; preserve an actual baseline pass if one occurs.

```java
@Test public void outlineUsesGroupingThenCaseAtH4WithDetailBullets() {
   String markdown = new XmindOutlineExporter().render(DesignFixtures.groupedOneCase());
   assertTrue(markdown.contains("# Shop 测试用例\n## 订单\n### 创建订单\n#### TC-001｜创建成功"));
   assertTrue(markdown.contains("\n- 步骤："));
   assertTrue(markdown.contains("\n- 预期："));
   assertFalse(markdown.contains("\t"));
}

@Test public void opmlIsOnlyWrittenWhenExplicitlyRequested() {
   assertEquals(1, new XmindOutlineExporter().write(DesignFixtures.groupedOneCase(), exportDir, false).size());
   assertEquals(2, new XmindOutlineExporter().write(DesignFixtures.groupedOneCase(), exportDir, true).size());
}
```

Verify UTF-8, `#` through `####` only, one space after headings, case ID/traceability preservation, deterministic structure rather than random UUID equality, and valid ZIP CRC for `.xmind`.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=XmindOutlineExporterTest,MindMapExporterTest test`
Expected: FAIL because the exporters are absent.

- [ ] **Step 3: Implement all mind-map views from canonical cases**

Normalize the reference conflict to root/module/group/case/detail. Keep `.md` as the XMind desktop import artifact, generate OPML only on request, and derive `.xmind`, `.mm` and offline mind-map HTML without changing case totals or business results.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=XmindOutlineExporterTest,MindMapExporterTest test`
Expected: PASS.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=DesignSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application -Dtest.flow.scenario=xmind test`
Expected: the XMind baseline/application pair PASS with root/module/group/case/detail hierarchy preserved.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/export/XmindOutlineExporter.java karate-ext/src/main/java/io/karatelabs/ext/testflow/export/MindMapExporter.java karate-ext/src/main/resources/META-INF/karate/skills/prd-to-xmind-testcases/references/xmind-outline-format.md karate-ext/src/test/java/io/karatelabs/ext/testflow/export/XmindOutlineExporterTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/export/MindMapExporterTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignFixtures.java karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignSkillBehaviorIT.java
git commit -m "feat: export canonical cases to mind maps" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 7: Offline design reports and R-to-T acceptance

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/DesignExportService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/DesignExportRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/StaticHtmlWriter.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/test-flow/viewer/design-report.html`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/export/DesignExportServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignFlowIT.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignFixtures.java`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/testflow/core/ApprovalFixtures.java`

**Interfaces:**
- Consumes: all prior tasks and Plan 01 flow transitions.
- Produces: `DesignExportService.export(DesignExportRequest): List<ArtifactRef>` and an end-to-end `resume` path from approved R to `AWAITING_CASE_APPROVAL`.

- [ ] **Step 1: Write failing export and flow tests**

```java
@Test public void htmlEscapesPrototypeTextAndDoesNotTreatLocalStorageAsExecutionInput() throws Exception {
   ArtifactRef html = exports.export(DesignFixtures.withTitle("<img src=x onerror=alert(1)>"))
      .stream().filter(a -> a.path().endsWith("test-cases.html")).findFirst().orElseThrow();
   String text = Files.readString(workspace.resolve(html.path()));
   assertFalse(text.contains("<img src=x onerror=alert(1)>"));
   assertTrue(text.contains("&lt;img"));
   assertFalse(text.contains("localStorage.getItem('executionResult')"));
}

@Test public void approvedRequirementsLeadToCaseGateButNotExecution() {
   TestFlowSnapshot result = flow.resume(ApprovalFixtures.approvedRFlow());
   assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, result.state());
   assertFalse(Files.exists(workspace.resolve("runs/formal")));
}
```

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=DesignExportServiceTest,DesignFlowIT test`
Expected: FAIL because report orchestration and the R-to-T path are incomplete.

- [ ] **Step 3: Implement offline export and connect the design stages**

Write JSON, Markdown, HTML, XLSX and mind-map artifacts atomically with relative evidence links and source hashes. Reuse `io.karatelabs.ext.common.ReportHtmlBuilder` for the portable HTML payload instead of adding another templating system. Escape input text and safely embed JSON. Export failure must fail the stage rather than leave a complete-looking summary.

- [ ] **Step 4: Run plan verification**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='io.karatelabs.ext.testflow.design.*Test,io.karatelabs.ext.testflow.export.*Test,DesignFlowIT' test`
Expected: PASS.

Run: `mvn -pl karate-ext -am test`
Expected: full `karate-ext` suite PASS; record any unrelated failure by exact test name instead of hiding it.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/export/DesignExportService.java karate-ext/src/main/java/io/karatelabs/ext/testflow/export/DesignExportRequest.java karate-ext/src/main/java/io/karatelabs/ext/testflow/export/StaticHtmlWriter.java karate-ext/src/main/resources/META-INF/karate/test-flow/viewer/design-report.html karate-ext/src/test/java/io/karatelabs/ext/testflow/export/DesignExportServiceTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignFlowIT.java karate-ext/src/test/java/io/karatelabs/ext/testflow/design/DesignFixtures.java karate-ext/src/test/java/io/karatelabs/ext/testflow/core/ApprovalFixtures.java
git commit -m "feat: complete approved design exports" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```
