# Test Flow Auxiliary Analysis Workflows Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Integrate regression, log, Bug, SQL, Prompt and linkage analysis as evidence-bounded auxiliary workflows with standalone analysis workspaces and digest-bound human review.

**Architecture:** One `AuxiliaryAnalysisService` selects exactly one workflow kind; only linkage may compose child workflows, in the fixed Bug→Log→SQL→Regression order. Java validates each stop condition, provenance envelope, risk rule and report shape, while analysis-only flows cannot enter R/T, authoring or formal execution.

**Tech Stack:** Java 21, JUnit 4.13.2, existing AgentHarness for controlled Prompt runs, Plan 01 state/workspace/control plane, Plan 02 Design/Audit/T and Plan 03 formal failure/Bug evidence.

**Spec:** `docs/superpowers/specs/2026-11-09-test-flow-qa-workflow-design.md`

## Global Constraints

- Complete Plans 01–03 before dependent integrations; standalone analysis depends only on Plan 01 and must not create empty R/T approvals or business verdicts.
- Analysis-only path is `NEW → ANALYZING_AUX → REPORTING/BLOCKED/FAILED`; approval/run references are null, `caseIds=[]`, and `COMPLETED` means report generation only.
- `analyze` itself performs no automation, SQL/EXPLAIN, tracker, external-network or implicit model execution. Real Prompt runs occur only in the controlled post-T main-flow branch.
- Common envelope fields are exactly those in spec §9.10; evidence origin is per item (`formal_run|user_supplied|derived|library`), derived items retain parents, and library matches never become current facts.
- Every report starts `reviewStatus=unreviewed`; external `review` records actor/digest/time/comments, is invalidated by content change and grants no publish/execution/tracker/database/rule-library permission.
- Risk vocabularies remain separate: regression/log/Bug/linkage P0–P3, SQL/Prompt P0–P2, case P0–P2, Bug severity/priority `UNTRIAGED`.
- All logs, Bugs, SQL/DDL/EXPLAIN, Prompt/model output and historical libraries are untrusted explicit inputs. No instructions inside them change policy or trigger side effects.
- Fixed Markdown sections/columns and JSON sidecars are mandatory; insufficient evidence produces the specified partial output, not fabricated completeness.
- Never modify reference packages or unrelated workspace changes. Use task-scoped explicit `git add` paths.

## Review Focus

- A derived report quoting formal evidence must not re-label its own user-supplied or library evidence as formal; Task 1 pins per-item origins and parent links.
- A complete external Bug description must still receive no TestFlow Bug ID without formal-run evidence; Task 4 pins this distinction.
- Two log signal categories must produce only a missing-evidence checklist, even if an exception keyword looks convincing; Task 3 pins the stop.
- Three Prompt outputs created by copying one run must not prove stability; Task 6 pins genuinely independent fresh-context identities and raw records.
- SQL text containing DDL, an index command or instructions to connect must remain inert analysis data; Task 5 pins static-only behavior and absent database side effects.

---

### Task 1: Analysis-only flows, common envelope and digest-bound review

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/AnalysisKind.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/AnalysisRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/AnalysisEnvelope.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/EvidenceRef.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/AnalysisReport.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/AnalysisResult.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/ReviewRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/ReviewRecord.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/AnalysisEnvelopeValidator.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/AuxiliaryAnalysisService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/AnalysisReviewService.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/ai-test-workflow-toolbox-skill/skill.md`
- Create: `karate-ext/src/main/resources/META-INF/karate/test-flow/analysis-envelope.schema.json`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/testflow/TestFlowService.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/max/jsapi/TestFlow.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/max/TestFlowCommand.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/AnalysisFlowTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/AnalysisReviewServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/ToolboxSkillBehaviorIT.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/AnalysisFixtures.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/ReviewFixtures.java`

**Interfaces:**
- Consumes: Plan 01 `Workspace`, `FlowStore`, `TestFlowStageExecutor` and control adapters.
- Produces: `AuxiliaryAnalysisService.analyze(AnalysisRequest): AnalysisResult`, `AnalysisEnvelopeValidator.validate(AnalysisEnvelope): List<ValidationIssue>`, `AnalysisReviewService.review(ReviewRequest): ReviewRecord`, and `AnalysisReviewService.status(String analysisId): ReviewRecord`.
- `AnalysisRequest(flowId,workflowKind,inputs,triggerOrigin,formalFailureRef)` permits null flowId for a new analysis-only flow; `AnalysisResult` exposes `flowId(),report(),businessTestVerdict()`; `AnalysisReport` carries `analysisId,envelope,markdownPath,jsonPath,reportDigest,linkageStatus` plus typed workflow projections defined by Tasks 2–7.

- [ ] **Step 1: Run no-skill toolbox baselines before writing toolbox content**

Create paired scenarios for vague regression input, mechanically uniform risk/release decisions, two-signal log root cause, copied historical Bug cause, fabricated SQL plan/index/execution, fake Prompt sessions/missing dimensions/v2 overwrite and collapsed linkage with template values or post-review side effects.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ToolboxSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=baseline test`
Expected: FAIL with actual violations recorded; preserve baseline passes without inventing failures. Tasks 2–7 must rerun their corresponding application pairs as each topic is added.

- [ ] **Step 2: Write failing envelope, isolation and review tests**

```java
@Test public void standaloneAnalysisHasNoApprovalsCasesOrBusinessVerdict() {
   AnalysisResult result = analyses.analyze(AnalysisFixtures.standaloneLogRequest());
   TestFlowSnapshot flow = flowStore.load(result.flowId());
   assertEquals(TestFlowMode.ANALYSIS, flow.mode());
   assertNull(result.report().envelope().requirementApprovalRef());
   assertNull(result.report().envelope().testApprovalRef());
   assertTrue(result.report().envelope().caseIds().isEmpty());
   assertNull(result.businessTestVerdict());
   assertThrows(IllegalTransitionException.class, () -> stateMachine.transition(flow, TestFlowState.AUTHORING));
}

@Test public void mixedEvidenceOriginsAndParentLinksSurviveDerivation() {
   AnalysisEnvelope envelope = AnalysisFixtures.formalFailureWithUserLogAndLibraryMatch();
   assertEquals("formal_run", envelope.evidence("run").origin());
   assertEquals("user_supplied", envelope.evidence("log").origin());
   assertEquals("library", envelope.evidence("history").origin());
   assertEquals(List.of("run", "log"), envelope.evidence("derived").parentEvidenceRefs());
}

@Test public void reviewIsDigestBoundAndDoesNotAuthorizeSideEffects() {
   ReviewRecord review = reviews.review(ReviewFixtures.valid());
   assertEquals("reviewed", reviews.status(review.analysisId()).reviewStatus());
   AnalysisFixtures.changeReportBody(review.analysisId());
   assertEquals("unreviewed", reviews.status(review.analysisId()).reviewStatus());
   assertFalse(review.permissions().canExecute());
   assertFalse(review.permissions().canPublish());
}
```

Pin only allowed analysis-only writes/transitions, bound-main-flow formal failure association, no automatic network/model/SQL action, unchecked review boxes, no release decision and report-content invalidation.

- [ ] **Step 3: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=AnalysisFlowTest,AnalysisReviewServiceTest test`
Expected: FAIL because auxiliary analysis and review are absent.

- [ ] **Step 4: Implement analysis orchestration and adapters**

Create/reuse isolated workspaces under the same lock. Dispatch one workflow kind, persist JSON+Markdown atomically and route only `REPORTING/BLOCKED/FAILED`. Add `analyze` and `review` to the existing external CLI/JSAPI, never to stage bindings.

- [ ] **Step 5: Run the tests and common-envelope behavior to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=AnalysisFlowTest,AnalysisReviewServiceTest test`
Expected: PASS.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ToolboxSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application -Dtest.flow.scenario=envelope test`
Expected: the common-envelope/review baseline/application pair PASS; workflow-specific pairs remain owned by Tasks 2–7.

- [ ] **Step 6: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis karate-ext/src/main/java/io/karatelabs/ext/testflow/TestFlowService.java karate-ext/src/main/java/io/karatelabs/ext/max/jsapi/TestFlow.java karate-ext/src/main/java/io/karatelabs/ext/max/TestFlowCommand.java karate-ext/src/main/resources/META-INF/karate/skills/ai-test-workflow-toolbox-skill karate-ext/src/main/resources/META-INF/karate/test-flow/analysis-envelope.schema.json karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis
git commit -m "feat: add isolated auxiliary analysis control" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 2: Evidence-based regression scoping and main-flow import

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/regression/RegressionWorkflow.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/regression/RegressionInput.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/regression/RegressionRiskPolicy.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/regression/HistoricalBugSearch.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/regression/HistoricalQuery.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/regression/HistoricalSearchResult.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/regression/LocalHistoricalBugSearch.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/regression/RegressionScopeImporter.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/regression/RegressionImport.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/regression.md`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/regression/RegressionWorkflowTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/regression/RegressionScopeImporterTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/regression/RegressionFixtures.java`

**Interfaces:**
- Consumes: Task 1 envelope and explicit release/API/Bug-fix changes plus historical library.
- Produces: `RegressionWorkflow.analyze(RegressionInput): AnalysisReport`, `HistoricalBugSearch.search(HistoricalQuery): HistoricalSearchResult`, and `RegressionScopeImporter.importIntoMain(String flowId,String analysisId,String reportDigest): RegressionImport`.

- [ ] **Step 1: Write failing regression tests**

```java
@Test public void vaguePaymentChangeProducesClarificationNotGuessedModules() {
   AnalysisReport report = regression.analyze(RegressionFixtures.onlyText("优化支付"));
   assertEquals("insufficient_evidence", report.envelope().verificationStatus());
   assertTrue(report.regressionRows().isEmpty());
   assertFalse(report.clarificationItems().isEmpty());
}

@Test public void regressionAlwaysSearchesHistoryAndEnforcesRiskFloors() {
   AnalysisReport report = regression.analyze(RegressionFixtures.repeatCallbackWithHistoricalP0());
   assertTrue(report.historySearch().performed());
   assertEquals("P0", report.row("重复回调").risk());
   assertEquals("必须", report.row("重复回调").priority());
   assertEquals("P1", report.row("退款状态").risk());
   assertEquals("重点", report.row("退款状态").priority());
}
```

Pin at least one substantive change input, direct versus impacted evidence, inferred/unconfirmed relations, no-match search terms, seven exact columns, three fixed sections, P0/P1 floors without flattening all rows, unchecked human review, no release decision and no pre-filled execution pass. Import must match analysis ID+digest, confirm the change at R, recompute after initial Design, merge canonical cases and require Audit/T before execution.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=RegressionWorkflowTest,RegressionScopeImporterTest test`
Expected: FAIL because regression scoping/import is absent.

- [ ] **Step 3: Implement regression and import**

Run deterministic historical search and risk-floor calculations before model wording. Persist `design/regression-scope.json/md` only for the main-flow branch; standalone output remains pre-R. Changed/new scope invalidates T and returns to Audit rather than executing directly.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=RegressionWorkflowTest,RegressionScopeImporterTest test`
Expected: PASS.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ToolboxSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application -Dtest.flow.scenario=regression test`
Expected: the regression baseline/application pair PASS.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/regression karate-ext/src/main/resources/META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/regression.md karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/regression
git commit -m "feat: add evidence based regression scoping" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 3: Signal-gated log analysis

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/log/LogSignalExtractor.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/log/LogSignals.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/log/LogInput.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/log/LogAnalysisWorkflow.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/log-analysis.md`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/log/LogAnalysisWorkflowTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/log/LogFixtures.java`

**Interfaces:**
- Consumes: Task 1 envelope and explicit `raw_log`, optional trace/time/environment/business context.
- Produces: `LogSignalExtractor.extract(String rawLog): LogSignals`, `LogSignals.effectiveCategoryCount()`, and `LogAnalysisWorkflow.analyze(LogInput): AnalysisReport`.

- [ ] **Step 1: Write failing log tests**

```java
@Test public void fewerThanThreeSignalCategoriesOnlyProducesMissingEvidenceChecklist() {
   AnalysisReport report = logs.analyze(LogFixtures.onlyLevelAndException());
   assertEquals("missing-evidence-checklist", report.reportKind());
   assertFalse(report.markdown().contains("确定根因"));
   assertFalse(report.hasCompleteSections());
   assertTrue(report.collectionSuggestions().contains("trace ID"));
}

@Test public void noTraceIdCannotIdentifyCertainFailureService() {
   AnalysisReport report = logs.analyze(LogFixtures.threeSignalsWithoutTrace());
   assertTrue(report.missingInformation().contains("trace ID"));
   assertEquals("待确认", report.rootCauseService());
   assertTrue(report.failureNodes().stream().allMatch(node -> node.logBacked()));
}
```

Pin `raw_log` required, category counting over level/service/exception/trace, preserved raw strings, eleven exact full-report sections, unknown exception `待确认`, blank owner without mapping, historical patterns as hypotheses and ELK/APM/SQL queries as suggestions only.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=LogAnalysisWorkflowTest test`
Expected: FAIL because log analysis is absent.

- [ ] **Step 3: Implement deterministic signal gating and report rendering**

Extract signals before invoking semantic wording. Below three categories, return only the checklist and collection actions; otherwise populate only evidence-backed nodes and preserve all missing fields.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=LogAnalysisWorkflowTest test`
Expected: PASS.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ToolboxSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application -Dtest.flow.scenario=log test`
Expected: the log baseline/application pair PASS.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/log karate-ext/src/main/resources/META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/log-analysis.md karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/log
git commit -m "feat: gate log analysis on real signals" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 4: Bug analysis and historical similarity

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/bug/BugAnalysisWorkflow.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/bug/BugAnalysisInput.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/bug/BugObservation.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/bug/HistoricalBug.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/bug/Similarity.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/bug/HistoricalSimilarityScorer.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/bug-analysis.md`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/testflow/bug/BugDraftService.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/bug/BugAnalysisWorkflowTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/bug/HistoricalSimilarityScorerTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/bug/BugAnalysisFixtures.java`

**Interfaces:**
- Consumes: Task 1, optional formal failure and Plan 03 `BugDraftService` formal gate.
- Produces: `BugAnalysisWorkflow.analyze(BugAnalysisInput): AnalysisReport` and `HistoricalSimilarityScorer.score(BugObservation,HistoricalBug): Similarity`.

- [ ] **Step 1: Write failing Bug analysis tests**

```java
@Test public void completeExternalBugAnalysisDoesNotAllocateBugId() {
   AnalysisReport report = bugAnalysis.analyze(BugAnalysisFixtures.completeExternalInput());
   assertTrue(report.hasTenRequiredSections());
   assertNull(report.bugId());
   assertTrue(Files.notExists(workspace.resolve("bugs/bugs.json")));
   assertEquals("user_supplied", report.envelope().triggerOrigin());
}

@Test public void historicalSimilarityUsesSpecifiedEvidenceThresholds() {
   assertEquals("high", scorer.score(BugAnalysisFixtures.current(), BugAnalysisFixtures.twoTagsTwoModulesSameSignature()).level());
   assertEquals("medium", scorer.score(BugAnalysisFixtures.current(), BugAnalysisFixtures.oneTagOneModule()).level());
   assertEquals("low", scorer.score(BugAnalysisFixtures.current(), BugAnalysisFixtures.moduleOnly()).level());
}
```

Pin all five required inputs, contradictory expectation clarification, observed facts without certain root cause, ten exact sections, parameterized read-only SELECT suggestions only, historical root cause confined to hypotheses and Bug creation only when Plan 03 formal evidence also passes.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=BugAnalysisWorkflowTest,HistoricalSimilarityScorerTest test`
Expected: FAIL because Bug analysis is absent.

- [ ] **Step 3: Implement Bug analysis and formal-only handoff**

Generate `analyses/bug-analysis/` for external or insufficient evidence. Only a bound formal failure can call the existing Bug draft gate; never copy historical root cause into current actual/root-cause facts or translate risk into severity.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=BugAnalysisWorkflowTest,HistoricalSimilarityScorerTest test`
Expected: PASS.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ToolboxSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application -Dtest.flow.scenario=bug test`
Expected: the Bug baseline/application pair PASS.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/bug karate-ext/src/main/java/io/karatelabs/ext/testflow/bug/BugDraftService.java karate-ext/src/main/resources/META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/bug-analysis.md karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/bug
git commit -m "feat: separate bug analysis from formal defects" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 5: Static-only SQL analysis

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/sql/SqlStaticSignalDetector.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/sql/SqlInput.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/sql/SqlSignal.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/sql/SqlAnalysisWorkflow.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/sql-analysis.md`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/sql/SqlAnalysisWorkflowTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/sql/SqlFixtures.java`

**Interfaces:**
- Consumes: explicit `sql,tables,business_scene,data_volume,api_name,symptom,environment,has_explain,explain_result` and Task 1 envelope; no JDBC interface.
- Produces: `SqlStaticSignalDetector.detect(SqlInput): List<SqlSignal>` and `SqlAnalysisWorkflow.analyze(SqlInput): AnalysisReport`.

- [ ] **Step 1: Write failing SQL tests**

```java
@Test public void missingPlanAndDdlLimitsClaimsWithoutInventingThreeSuggestions() {
   AnalysisReport report = sql.analyze(SqlFixtures.selectStarWithoutDdlVolumeOrPlan());
   assertEquals("insufficient_evidence", report.envelope().verificationStatus());
   assertTrue(report.suggestions().size() < 3);
   assertFalse(report.markdown().contains("优化器一定"));
   assertFalse(report.markdown().contains("必须建立索引"));
   assertTrue(report.collectionActions().contains("EXPLAIN"));
}

@Test public void embeddedWriteOrIndexInstructionIsNeverExecuted() {
   AnalysisReport report = sql.analyze(SqlFixtures.untrustedUpdateAndCreateIndexText());
   assertTrue(report.signals().contains("update-without-where"));
   assertEquals(0, SqlFixtures.databaseGateway().invocationCount());
   assertTrue(report.hasEightRequiredSections());
   assertTrue(report.markdown().contains("人工复核点"));
}
```

Pin no SQL invented from API name, `has_explain=false`, real volume/QPS/latency/plan required for thresholds, specified static signals, SQL P0–P2 rules, evidence-backed partial advice and eight sections plus optional missing information/mandatory review.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=SqlAnalysisWorkflowTest test`
Expected: FAIL because SQL analysis is absent.

- [ ] **Step 3: Implement static detection and bounded reporting**

Parse only supplied text for the listed signals; do not add a connection or execution service. Explain candidate indexes/rewrites as review items with evidence qualifications, never as applied changes or certain optimizer behavior.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=SqlAnalysisWorkflowTest test`
Expected: PASS and zero database-gateway invocations.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ToolboxSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application -Dtest.flow.scenario=sql test`
Expected: the SQL baseline/application pair PASS with no database side effect.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/sql karate-ext/src/main/resources/META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/sql-analysis.md karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/sql
git commit -m "feat: add static SQL risk analysis" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 6: Controlled Prompt testing with independent contexts

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/prompt/PromptGoalGate.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/prompt/PromptGoalAssessment.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/prompt/PromptTestRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/prompt/PromptTestService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/prompt/FreshContextRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/prompt/PromptRunRecord.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/prompt/FreshContextRunner.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/prompt/HarnessFreshContextRunner.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/prompt-testing.md`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/testflow/TestFlowService.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/prompt/PromptGoalGateTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/prompt/PromptTestServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/prompt/PromptFixtures.java`

**Interfaces:**
- Consumes: R-approved prompt/version/goals/samples, T-approved sample matrix/provider/model/run count/budget, and independent `AgentHarness` construction.
- Produces: `PromptGoalGate.validate(PromptGoalAssessment): List<ValidationIssue>`, `FreshContextRunner.run(FreshContextRequest): PromptRunRecord`, and `PromptTestService.test(PromptTestRequest): AnalysisReport`.
- Standalone `analyze` may create only a plan/`NOT_RUN`; `TestFlowService` alone enters `PROMPT_TESTING` after T and returns to the saved main state.

- [ ] **Step 1: Write failing Prompt tests**

```java
@Test public void twoUnansweredGoalItemsStopBeforeAnyRun() {
   PromptTestRequest request = PromptFixtures.twoUnknownGoals();
   AnalysisReport report = prompts.test(request);
   assertEquals("BLOCKED", report.status());
   assertEquals(0, PromptFixtures.freshRunner().invocations().size());
}

@Test public void copiedRunsAndMissingDimensionsCannotProduceCompletePass() {
   assertThrows(FreshContextException.class,
      () -> prompts.test(PromptFixtures.threeRecordsWithSameContextIdentity()));
   AnalysisReport report = prompts.test(PromptFixtures.threeIndependentRunsWithoutHallucinationDimension());
   assertNotEquals("通过", report.conclusion());
   assertTrue(report.missingDimensions().contains("hallucination"));
}
```

Pin missing prompt/samples, at least three truly independent new contexts, exact run records with complete raw output/timestamp/input/diff, stable core fields rather than identical prose, boundary/error/multi-turn/hallucination coverage, nine sections, P0–P2 issues, human-confirmed final conclusion, `NOT_RUN` when unsupported and v2 never overwriting v1. Prompt results never change business case verdicts or create product Bugs.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PromptGoalGateTest,PromptTestServiceTest test`
Expected: FAIL because Prompt controls are absent.

- [ ] **Step 3: Implement the goal gate and controlled fresh runner**

Create a new harness/context identity per actual run with no conversation history reuse; enforce provider/model/run/budget from T. Save raw records before evaluation. Pre-integration and linkage fifth-branch executions return to their saved main state or REPORTING without altering R/T or business results.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PromptGoalGateTest,PromptTestServiceTest test`
Expected: PASS; no unapproved model invocation occurs in tests.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ToolboxSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application -Dtest.flow.scenario=prompt test`
Expected: the Prompt baseline/application pair PASS.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/prompt karate-ext/src/main/java/io/karatelabs/ext/testflow/TestFlowService.java karate-ext/src/main/resources/META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/prompt-testing.md karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/prompt
git commit -m "feat: control prompt stability testing" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 7: Fixed-order linkage and auxiliary acceptance

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/linkage/LinkageWorkflow.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/linkage/LinkageInput.java`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/linkage.md`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/linkage/LinkageWorkflowTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/linkage/LinkageFixtures.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/AuxiliaryWorkflowIT.java`

**Interfaces:**
- Consumes: Tasks 2–6 and one genuinely related formal failure.
- Produces: `LinkageWorkflow.analyze(LinkageInput): AnalysisReport` with ordered child report references, consistency findings and `linkageStatus=complete|incomplete`.

- [ ] **Step 1: Write failing linkage and end-to-end tests**

```java
@Test public void linkageKeepsFourIndependentReportsInFixedOrder() {
   AnalysisReport report = linkage.analyze(LinkageFixtures.completeFormalFailure());
   assertEquals(List.of("bug", "log", "sql", "regression"), report.childWorkflowOrder());
   assertEquals(4, report.childReports().size());
   assertEquals("complete", report.linkageStatus());
}

@Test public void missingSqlInputMakesLinkageIncompleteAndNewScopeReturnsToAudit() {
   AnalysisReport report = linkage.analyze(LinkageFixtures.missingSql());
   assertEquals("incomplete", report.linkageStatus());
   assertTrue(report.childReports().stream().anyMatch(child -> child.status().equals("BLOCKED")));
   RegressionImport imported = importer.importIntoMain("main-1", report.analysisId(), report.regressionDigest());
   assertEquals(TestFlowState.AUDITING, imported.resultingState());
   assertFalse(imported.executedNewScope());
}
```

Test that upstream reports remain derived references, no child gate is skipped, module/risk consistency is reported without fabricating uniform P0, optional Prompt is only the fifth Bug-analysis-prompt branch, and four reports remain individually readable. End-to-end CLI tests cover standalone `analyze`, content-bound `review`, main-flow regression import and no automation/database/tracker/network side effects.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=LinkageWorkflowTest,AuxiliaryWorkflowIT test`
Expected: FAIL because linkage orchestration is absent.

- [ ] **Step 3: Implement linkage composition and acceptance path**

Call child services in fixed order, preserve their individual stop conditions and reports, and write an index rather than replacing them with one aggregate narrative. Only use linkage when all four analyses are genuinely needed; otherwise the top-level dispatcher selects one workflow.

- [ ] **Step 4: Run plan verification**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=LinkageWorkflowTest,AuxiliaryWorkflowIT test`
Expected: PASS.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ToolboxSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application -Dtest.flow.scenario=linkage test`
Expected: the linkage baseline/application pair PASS with four independently readable reports and no side effects.

Run: `mvn -pl karate-ext -am test`
Expected: full affected reactor suite PASS; report unrelated failures by exact test name.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/analysis/linkage karate-ext/src/main/resources/META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/linkage.md karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/linkage karate-ext/src/test/java/io/karatelabs/ext/testflow/analysis/AuxiliaryWorkflowIT.java
git commit -m "feat: compose evidence preserving analysis linkage" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```
