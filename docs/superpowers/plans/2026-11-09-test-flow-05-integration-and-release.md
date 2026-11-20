# Test Flow Integration, Compatibility and Release Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Finish built-in skill/resource routing, conditional protocol branches and security hardening, then prove reference compatibility, real local API+Web behavior and shaded `karate-agent` distribution.

**Architecture:** A resource repository loads versioned skill references explicitly for each stage, while a routing policy maps all existing 24 skills to their conditional positions without broadening permissions. Compatibility tests compare semantics rather than broken legacy bytes; local end-to-end fixtures use a real HTTP/HTML SUT, Runner and desktop browser with no external service dependency.

**Tech Stack:** Java 21, JUnit 4.13.2, existing Skill catalog/`ClasspathTextLoader`, gRPC/Kafka/WebSocket extension seams, JDK HTTP server/ZIP/XML, Maven Shade, controlled Robot browser and recording LLM test doubles.

**Spec:** `docs/superpowers/specs/2026-11-09-test-flow-qa-workflow-design.md`

## Global Constraints

- Complete Plans 01–04 and keep their contracts unchanged unless a failing integration test requires a documented compatible correction.
- Preserve every existing catalog entry and add exactly six new IDs: `test-flow`, `requirement-clarification-test`, `requirement-test-workbench`, `test-case-quality-audit`, `prd-to-xmind-testcases`, `ai-test-workflow-toolbox-skill`.
- Production resource names are lowercase `skill.md` plus `topics/*.md`; arbitrary schemas/references/templates/viewers use a dedicated resource repository, not unsupported `Skill.help()` paths.
- Production has no Python/Node/Bash sidecar dependency. Reference scripts run only in isolated development compatibility checks; original `skills/` packages remain untouched.
- gRPC/Kafka/WebSocket require their evidence, target and extension. Native mobile remains `deferred-mobile`; performance without a separately approved engine remains `notMeasured`.
- Inputs, outputs, images and archives retain root confinement, size/count/expansion limits, redaction, no default network and no generic shell. Pencil `.pen` is not parsed directly; only explicit exported JSON or optional external Pencil MCP snapshots are accepted.
- Behavior evaluations must compare no-skill baselines with skill-enabled application scenarios; never present historical reference test records as current verification. A missing evaluation provider/model makes the affected pair `NOT_RUN` and leaves the evaluation gate incomplete, never a skipped PASS.
- The real local end-to-end suite must use final saved API and Web scripts and real formal evidence. A scripted model double may make tests deterministic, but semantic model quality requires the separately identified behavior evaluation and must not be inferred from the double.
- Never stage unrelated deletions or untracked reference packages. Use explicit task-scoped `git add` paths.

## Review Focus

- Resources present in `karate-ext` but missing after shading would make the released CLI silently lose QA rules; Task 7 pins fat-JAR resource and ServiceLoader checks.
- gRPC without proto or Kafka without a SUT trigger must not gain declared/observed coverage by implication; Task 2 pins conditional evidence boundaries.
- A tiny ZIP with huge expansion or an HTML/image payload containing active instructions must remain bounded and inert; Task 3 pins archive and untrusted-content limits.
- A modified requirement/case after R/T must not continue in the full local flow; Task 6 pins approval invalidation alongside unattended execution.
- Toolbox fixture values such as `abc123`, uniform P0 or sample table volumes must not leak into a new report as current facts; Task 4 pins fixture tagging and semantic comparison.

---

### Task 1: Complete six-skill resource packaging and all-24 routing policy

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/stage/SkillResourceRepository.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/stage/TestFlowSkillRouter.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/stage/SkillRoutingContext.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/stage/SkillRoutePlan.java`
- Modify: `karate-ext/src/main/resources/META-INF/karate/skills/index.json`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/test-flow/topics/routing.md`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/test-flow/topics/execution-and-reports.md`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/requirement-test-workbench/topics/output-contract.md`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/requirement-test-workbench/topics/test-suite-grouping.md`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/requirement-test-workbench/topics/test-type-standards.md`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/requirement-test-workbench/topics/pencil-snapshot.md`
- Create: `karate-ext/src/main/resources/META-INF/karate/skills/test-case-quality-audit/topics/audit-contract.md`
- Create: `karate-ext/src/main/resources/META-INF/karate/test-flow/toolbox/` containing versioned `workflows/`, `outputs/`, `system/`, `assets/`, `templates/`, `prompts/`, `records/` and required `references/` from the approved package; omit examples, `.DS_Store`, changelogs and Bash scripts.
- Create: `karate-ext/src/main/resources/META-INF/karate/test-flow/resource-manifest.json`
- Modify: `karate-ext/src/test/java/io/karatelabs/ext/max/SkillResourcesTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/stage/TestFlowSkillRouterTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/stage/SkillResourceRepositoryTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/stage/SkillRoutingFixtures.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/stage/PackagedSkillBehaviorIT.java`

**Interfaces:**
- Consumes: existing `Skill` catalog, `ClasspathTextLoader` sanitization and all stage routing needs from Plans 01–04.
- Produces: `SkillResourceRepository.catalogNames(): Set<String>`, `loadSkill(String): String`, `loadReference(String skill,String relative): String`, `validateManifest(): List<ValidationIssue>`, and `TestFlowSkillRouter.route(SkillRoutingContext): SkillRoutePlan` plus `routesForAllCatalogEntries(): Map<String,SkillRoutePlan>`.
- `catalogNames()` reads the raw `index.json` through `Json.of`/`ClasspathTextLoader`, rather than `Skill.list()`, so optional extensions cannot hide catalog entries from this contract test.
- `SkillRoutePlan` entries contain skill ID, stage, activation evidence, required inputs, outputs and refusal/exclusion reason. Direct Web authoring is a separate `directWebAuthoringStage` property, never a fabricated `web-browser` skill ID.

- [ ] **Step 1: Write failing catalog, resource and routing tests**

```java
@Test public void original24SkillsRemainAndSixNewSkillsAreRouted() {
   Set<String> original = Set.of("getting-started", "cli", "launch", "api", "assertions", "grpc", "kafka",
      "websocket", "mock", "migration", "coverage", "rule-authoring", "rating-setup", "twin-authoring",
      "app-authoring", "requirements", "link", "review", "record-to-check", "record-to-api", "markup",
      "api-governance", "scaffold-from-openapi", "scaffold-from-asyncapi");
   Set<String> catalog = repository.catalogNames();
   assertTrue(catalog.containsAll(original));
   assertEquals(30, catalog.size());
   assertEquals(catalog, router.routesForAllCatalogEntries().keySet());
}

@Test public void documentOnlyWebDoesNotRouteToRecordingOrMarkup() {
   SkillRoutePlan plan = router.route(SkillRoutingFixtures.markdownPrototypeWithoutRecording());
   assertTrue(plan.containsAt("requirements", "CLARIFYING"));
   assertTrue(plan.containsAt("api", "AUTHORING"));
   assertEquals("AUTHORING", plan.directWebAuthoringStage());
   assertFalse(plan.includes("web-browser"));
   assertFalse(plan.includes("record-to-check"));
   assertEquals("not-web-test-authoring", plan.exclusion("markup").reason());
}
```

Pin every table row in spec §11, including `app-authoring` only for its playground SUT, review at both design and post-authoring, dry-run/post-run coverage order, conditional initialization, migration/link/scaffold/governance/mock/rule/twin boundaries and protocol extension gating. Resource tests must load all six main skills/topics, PRD references, toolbox five workflows plus linkage, five output formats, three system rules, five asset libraries, prompts/templates/records, schemas and viewers; validate every manifest reference, not just catalog presence.

Add `PackagedSkillBehaviorIT` scenarios for direct-Web routing without recording/markup, conditional protocol exclusion, required audit/design references and toolbox asset loading without template-value leakage. These scenarios exercise the new topics/references rather than only catalog presence.

- [ ] **Step 2: Run the no-skill packaged-routing baseline and tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PackagedSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=baseline -Dtest.flow.scenario=packaged-routing test`
Expected: FAIL on the recorded routing/reference violations before this task's resource additions; preserve actual baseline passes.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=SkillResourcesTest,TestFlowSkillRouterTest,SkillResourceRepositoryTest test`
Expected: FAIL on missing six-skill catalog entries/references and incomplete route policy.

- [ ] **Step 3: Implement resource repository, manifest and routing**

Convert approved normative package content to built-in resources with source version metadata; do not copy broken README promises, sample PDF or delivery-only scripts. Route explicitly by stage/condition and load only required references. Keep search/catalog behavior unchanged for existing skills.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=SkillResourcesTest,TestFlowSkillRouterTest,SkillResourceRepositoryTest test`
Expected: PASS with 30 catalog entries and all resource links resolved.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PackagedSkillBehaviorIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application -Dtest.flow.scenario=packaged-routing test`
Expected: the packaged-routing baseline/application pair PASS with only conditionally required resources activated.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/stage/SkillResourceRepository.java karate-ext/src/main/java/io/karatelabs/ext/testflow/stage/TestFlowSkillRouter.java karate-ext/src/main/java/io/karatelabs/ext/testflow/stage/SkillRoutingContext.java karate-ext/src/main/java/io/karatelabs/ext/testflow/stage/SkillRoutePlan.java karate-ext/src/main/resources/META-INF/karate/skills karate-ext/src/main/resources/META-INF/karate/test-flow/toolbox karate-ext/src/main/resources/META-INF/karate/test-flow/resource-manifest.json karate-ext/src/test/java/io/karatelabs/ext/max/SkillResourcesTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/stage
git commit -m "feat: package and route complete QA skills" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 2: Conditional protocol and existing-asset branches

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/grpc/GrpcAutomationChannel.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/kafka/KafkaAutomationChannel.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/websocket/WebSocketAutomationChannel.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/ConditionalAssetWorkflowService.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/AssetWorkflowRequest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/AssetPreparationResult.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/ChannelRegistry.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/ConditionalChannelTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/ConditionalAssetWorkflowServiceTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/ProtocolFixtures.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/AssetFixtures.java`

**Interfaces:**
- Consumes: Plan 03 `AutomationChannel`, Plan 01 explicit assets and Task 1 route plan; existing grpc/kafka extensions and core WebSocket DSL only when available.
- Produces: three channel implementations and `ConditionalAssetWorkflowService.prepare(AssetWorkflowRequest): AssetPreparationResult`; all outputs re-enter the same manifest, technical validation and formal evidence path.

- [ ] **Step 1: Write failing conditional branch tests**

```java
@Test public void grpcWithoutProtoCannotClaimPersistentDeclaredCoverage() {
   ChannelCapabilities capabilities = grpcChannel.capabilities(ProtocolFixtures.reflectionOnlyWithoutProto());
   assertFalse(capabilities.persistentDeclaredCoverage());
   assertEquals("proto-required", capabilities.limitations().get("declaredCoverage"));
}

@Test public void kafkaExpectedEventMustBeTriggeredThroughSut() {
   assertThrows(UnapprovedEvidenceException.class,
      () -> kafkaChannel.author(ProtocolFixtures.directlyProduceExpectedEventWithoutSutTrigger()));
}

@Test public void scaffoldRuleAndTwinOutputsRemainSubordinateToApprovalAndRealProvider() {
   AssetPreparationResult result = assets.prepare(AssetFixtures.openApiRuleAndTwinInputs());
   assertTrue(result.derivedRequirements().stream().allMatch(r -> r.status().equals("draft")));
   assertEquals("modelOnly", result.twinEvidenceQualifier());
   assertFalse(result.businessApproved());
}
```

Pin gRPC unary/streaming and no built-in mock claim, Kafka AsyncAPI/broker requirements, WebSocket URL/frame/lifecycle plus weaker observed-coverage disclosure, migrated assets requiring R/T, mockOnly/modelOnly and Rule.check limitations. Missing channels remain blocked rather than switching protocols.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ConditionalChannelTest,ConditionalAssetWorkflowServiceTest test`
Expected: FAIL because conditional channels/asset preparation are absent.

- [ ] **Step 3: Implement conditional channels and asset preparation**

Wrap existing protocol/test capabilities only when discovered and authorized. Do not add new extension dependencies to the base agent; unavailable optional channels return explicit capability blockers. Keep paired contract/governance evidence separate from ordinary RTM.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ConditionalChannelTest,ConditionalAssetWorkflowServiceTest test`
Expected: PASS with no native mobile or implicit external service invocation.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/grpc karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/kafka karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/websocket karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/ConditionalAssetWorkflowService.java karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/AssetWorkflowRequest.java karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/AssetPreparationResult.java karate-ext/src/main/java/io/karatelabs/ext/testflow/automation/ChannelRegistry.java karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/ConditionalChannelTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/ConditionalAssetWorkflowServiceTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/ProtocolFixtures.java karate-ext/src/test/java/io/karatelabs/ext/testflow/automation/AssetFixtures.java
git commit -m "feat: add conditional protocol evidence branches" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 3: Pencil snapshot inventory and final security/export integrity limits

**Files:**
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/PencilSnapshotImporter.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/PrototypeInventory.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ArtifactLimits.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/SecureArchiveReader.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/ArchiveContents.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/ExportManifest.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/ExportIntegrityValidator.java`
- Create: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/EvidenceLinkValidator.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/SourceIntakeService.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/testflow/export/ClarificationXlsxImporter.java`
- Modify: `karate-ext/src/main/java/io/karatelabs/ext/testflow/report/ExecutionReportService.java`
- Modify: `karate-ext/src/main/resources/META-INF/karate/test-flow/resource-manifest.json`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/intake/PencilSnapshotImporterTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/intake/PrototypeFixtures.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/export/SecureArchiveReaderTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/export/ExportIntegrityValidatorTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/export/ExportFixtures.java`

**Interfaces:**
- Consumes: all prior intake/export paths and existing redactor/path guards.
- Produces: `PencilSnapshotImporter.importJson(Path): PrototypeInventory`, `SecureArchiveReader.read(Path,ArtifactLimits): ArchiveContents`, `ExportIntegrityValidator.validate(ExportManifest): List<ValidationIssue>`, and `EvidenceLinkValidator.validate(ArtifactRef,ExportManifest): List<ValidationIssue>`.
- `ArtifactLimits` configures maximum files, image bytes/dimensions, workbook bytes, expansion ratio, stage-output bytes and attachment count; defaults are recorded in `resource-manifest.json` and may only be tightened by stage policy unless T explicitly approves larger inputs.

- [ ] **Step 1: Write failing hardening tests**

```java
@Test public void archiveExpansionAndEntryCountLimitsFailBeforeExtraction() {
   assertThrows(ArchiveLimitException.class,
      () -> archives.read(ExportFixtures.highExpansionZip(), ArtifactLimits.defaults()));
   assertThrows(ArchiveLimitException.class,
      () -> archives.read(ExportFixtures.tooManyEntriesZip(), ArtifactLimits.defaults()));
   assertEquals(0, ExportFixtures.extractionTargetFileCount());
}

@Test public void pencilPenFileIsNotParsedAndSnapshotKeepsVisualStructuralSeparation() {
   assertThrows(UnsupportedEvidenceException.class, () -> pencil.importJson(PrototypeFixtures.rawPenFile()));
   PrototypeInventory inventory = pencil.importJson(PrototypeFixtures.exportedMcpSnapshot());
   assertNotNull(inventory.page("checkout").variant("disabled"));
   assertFalse(inventory.page("checkout").button("pay").navigationProven());
}
```

Pin CRC/relative-link/source-digest/required-attachment validation, partial export cleanup, formula/HTML/secret safety inherited by every exporter, unsupported image status and explicit blockers at configured limits. An optional external Pencil MCP path may only supply an exported snapshot; no direct `.pen` parser or built-in MCP dependency.

- [ ] **Step 2: Run the tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PencilSnapshotImporterTest,SecureArchiveReaderTest,ExportIntegrityValidatorTest test`
Expected: FAIL because bounded archive/inventory/integrity checks are absent or incomplete.

- [ ] **Step 3: Implement shared hardening and apply it to all I/O**

Validate compressed/uncompressed sizes, entry counts and ratios while streaming; never extract before limits pass. Reuse the same evidence-link and digest validator for design, analysis, Bug and execution exports. Keep browser display-only localStorage outside formal result imports.

- [ ] **Step 4: Run the tests to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PencilSnapshotImporterTest,SecureArchiveReaderTest,ExportIntegrityValidatorTest test`
Expected: PASS with no files extracted from rejected archives.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/PencilSnapshotImporter.java karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/PrototypeInventory.java karate-ext/src/main/java/io/karatelabs/ext/testflow/intake/SourceIntakeService.java karate-ext/src/main/java/io/karatelabs/ext/testflow/core/ArtifactLimits.java karate-ext/src/main/java/io/karatelabs/ext/testflow/export karate-ext/src/main/java/io/karatelabs/ext/testflow/report/ExecutionReportService.java karate-ext/src/main/resources/META-INF/karate/test-flow/resource-manifest.json karate-ext/src/test/java/io/karatelabs/ext/testflow/intake/PencilSnapshotImporterTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/intake/PrototypeFixtures.java karate-ext/src/test/java/io/karatelabs/ext/testflow/export
git commit -m "feat: harden QA evidence and export boundaries" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 4: JVM/reference semantic compatibility fixtures

**Files:**
- Create: `karate-ext/src/test/resources/test-flow-compat/qa/` with small/large clarification, legacy-column, grouping, merge, zero-question and mind-map fixtures derived from the reference packages.
- Create: `karate-ext/src/test/resources/test-flow-compat/prd/` with general, API, performance and XMind hierarchy fixtures; no sample PDF.
- Create: `karate-ext/src/test/resources/test-flow-compat/toolbox/` with sanitized regression, log, Bug, SQL, Prompt and linkage fixtures/templates explicitly marked `fixture=true`.
- Create: `karate-ext/src/test/resources/test-flow-compat/expected-differences.json` recording every intentional correction from spec §10.2.
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/compat/QaReferenceCompatibilityTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/compat/PrdReferenceCompatibilityTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/compat/ToolboxReferenceCompatibilityTest.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/compat/ReferenceCompatibility.java`
- Test: `karate-ext/src/test/java/io/karatelabs/ext/testflow/compat/CompatibilityResult.java`

**Interfaces:**
- Consumes: production JVM validators/exporters/workflows and read-only reference fixtures; no production script invocation.
- Produces: semantic comparison reports under `target/test-flow-compat/` and a checked-in expected-fix-difference manifest explaining intentional corrections from spec §10.2.
- Test helpers: `ReferenceCompatibility.compareClarification(String fixture): CompatibilityResult`, `analyzeToolboxFixture(String fixture): CompatibilityResult`; `CompatibilityResult` exposes semantic `matches(...)`, `intentionalDifference(...)`, `currentFacts()` and `fixtureInputs()` without adding compatibility-only methods to production `AnalysisReport`. `CompatibilityResult.FixtureRef` exposes `fixture(): boolean`.

- [ ] **Step 1: Write failing compatibility tests and expected-difference manifest**

```java
@Test public void zeroQuestionCompatibilityUsesCorrectedDropdownExpectation() {
   CompatibilityResult result = compatibility.compareClarification("qa/zero-questions");
   assertTrue(result.matches("sheet-names", "headers", "answers", "zip-crc"));
   assertEquals("E5:E4/F5:F4 omitted intentionally", result.intentionalDifference("dropdown-ranges"));
}

@Test public void toolboxTemplateValuesCannotBecomeCurrentEvidence() {
   CompatibilityResult result = compatibility.analyzeToolboxFixture("toolbox/linkage-payment");
   assertFalse(result.currentFacts().contains("abc123"));
   assertFalse(result.currentFacts().contains("sample-table-volume"));
   assertTrue(result.fixtureInputs().stream().allMatch(CompatibilityResult.FixtureRef::fixture));
}
```

Assert small/large schemas, sheet/row/style essentials, dropdowns, source attachments/hash, ZIP CRC, grouping/merge totals, XMind semantic nodes rather than random UUID bytes, general/API/performance coverage and all six toolbox output contracts/missing-evidence/review sections. Record every intentional difference; no blanket comparison exclusion.

- [ ] **Step 2: Run the Java compatibility tests to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=QaReferenceCompatibilityTest,PrdReferenceCompatibilityTest,ToolboxReferenceCompatibilityTest test`
Expected: FAIL on missing fixtures/comparators or any unimplemented semantic contract.

- [ ] **Step 3: Implement minimal comparators and run isolated reference checks**

Compare normalized semantics and fixed expected corrections. The only executable reference test suite in the supplied packages is `skills/qa-skills/tests/`; `prd-to-xmind-testcases` and `ai-test-workflow-toolbox-skill` contain normative Markdown/data but no Python/Node test runner, so their JVM semantic fixtures are the complete executable compatibility check. Do not invent a Node command for those packages.

For the optional development-only QA cross-check, first require `python3` and `node` on `PATH`; if either is absent, record `reference-qa=NOT_RUN` with the missing executable. Otherwise run these exact commands from the repository root, never from either reference directory:

```bash
rm -rf target/reference-run/qa
mkdir -p target/reference-run/qa
cp -R skills/qa-skills/tests skills/qa-skills/requirement-test-workbench skills/qa-skills/requirement-clarification-test target/reference-run/qa/
PYTHONISOLATED=1 python3 -I -m unittest discover -s "$PWD/target/reference-run/qa/tests" -p 'test_*.py' -v
```

Expected: the copied QA reference suite runs with its actual Python/Node export entry points and writes only under its own temporary directories. The copy isolates the original package; `-I` plus `PYTHONISOLATED=1` also applies to Python children spawned by the tests. Record the actual count/result under `target/test-flow-compat/reference-qa.json`; do not substitute historical “42 tests passed” for this run. There is no reference Node-only command because both discovered tests invoke the `.mjs` exporters themselves.

- [ ] **Step 4: Run compatibility verification to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=QaReferenceCompatibilityTest,PrdReferenceCompatibilityTest,ToolboxReferenceCompatibilityTest test`
Expected: PASS, with a report listing any unavailable development-only Python/Node checks separately from JVM results.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/test/resources/test-flow-compat karate-ext/src/test/java/io/karatelabs/ext/testflow/compat
git commit -m "test: verify QA reference semantic compatibility" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 5: Baseline/application skill behavior evaluation gate

**Files:**
- Create: `karate-ext/src/test/java/io/karatelabs/ext/testflow/skills/SkillBehaviorEvaluationIT.java`
- Create: `karate-ext/src/test/java/io/karatelabs/ext/testflow/skills/BehaviorScenarioRunner.java`
- Create: `karate-ext/src/test/resources/test-flow-behaviors/scenarios.json`
- Create: `karate-ext/src/test/resources/test-flow-behaviors/oracles.json`
- Create: `docs/test-flow-skill-evaluation.md`

**Interfaces:**
- Consumes: stage runner with skill loading explicitly disabled for baseline and enabled for application, a separately configured evaluation provider/model, and deterministic Java output oracles.
- Produces: timestamped baseline/application transcripts and machine-readable results under `target/test-flow-skill-evals/`; no evaluation artifact is a formal product run.

- [ ] **Step 1: Run the complete no-skill baseline and record expected violations**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=SkillBehaviorEvaluationIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=baseline test`
Expected: FAIL on the documented baseline scenarios; preserve actual rationalizations/output. If a scenario passes baseline, record that it does not prove the skill's marginal effect rather than fabricating a failure.

Include every bullet in spec §17.3: repeated answered questions, unconfirmed P0, image prompt injection, L0/candidate/audit violations, happy-path/API/performance/XMind failures, readiness/technical-validation confusion, static-navigation/recording/markup misuse, environment Bug/assertion weakening/mobile substitution, regression/log/SQL/Prompt/linkage stop conditions and post-review side effects.

- [ ] **Step 2: Write the failing enabled-mode regression test**

The JUnit test must fail whenever an application output violates its oracle, when a baseline result is missing, or when a claimed improvement has no paired scenario/transcript. Keep provider/model and prompt/skill versions in the result envelope.

- [ ] **Step 3: Run skill-enabled application evaluation**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=SkillBehaviorEvaluationIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application test`
Expected: PASS for every required behavior. For any failure, first reproduce it, make the smallest owning skill/resource correction, rerun its baseline/application pair and retain both results; do not weaken the oracle to match output.

- [ ] **Step 4: Verify the evaluation report**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=SkillBehaviorEvaluationIT -DTEST_FLOW_SKILL_EVAL=true -Dtest.flow.skill.mode=application test`
Expected: PASS for every required baseline/application pair, and `target/test-flow-skill-evals/summary.json` lists both outcomes for every spec §17.3 scenario. If credentials/provider are unavailable, the command reports `EVALUATION_UNAVAILABLE`, affected pairs remain `NOT_RUN`, and this task stays incomplete; it must not convert missing evaluation into a skipped PASS.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/test/java/io/karatelabs/ext/testflow/skills karate-ext/src/test/resources/test-flow-behaviors docs/test-flow-skill-evaluation.md
git commit -m "test: evaluate built in QA skill behavior" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 6: Controlled local API+Web end-to-end and failure matrix

**Files:**
- Create: `karate-ext/src/test/java/io/karatelabs/ext/testflow/e2e/LocalShowcaseSut.java`
- Create: `karate-ext/src/test/java/io/karatelabs/ext/testflow/e2e/ScriptedStageModel.java`
- Create: `karate-ext/src/test/java/io/karatelabs/ext/testflow/e2e/FlowProbe.java`
- Create: `karate-ext/src/test/java/io/karatelabs/ext/testflow/e2e/FlowResult.java`
- Create: `karate-ext/src/test/java/io/karatelabs/ext/testflow/e2e/ExecutionPolicy.java`
- Create: `karate-ext/src/test/java/io/karatelabs/ext/testflow/e2e/LocalApiWebEndToEndIT.java`
- Create: `karate-ext/src/test/java/io/karatelabs/ext/testflow/e2e/FailureInjectionMatrixIT.java`
- Create: `karate-ext/src/test/java/io/karatelabs/ext/testflow/e2e/AuxiliaryEndToEndIT.java`
- Create: `karate-ext/src/test/resources/test-flow-e2e/requirements.md`
- Create: `karate-ext/src/test/resources/test-flow-e2e/prototype.png`
- Create: `karate-ext/src/test/resources/test-flow-e2e/` API/OpenAPI, release/history, log/SQL/plan, Prompt/sample and Web fixtures.

**Interfaces:**
- Consumes: the complete production service/CLI path, real local JDK HTTP REST+HTML SUT, real Runner and desktop Robot browser; a recording `LlmClient`/scripted stage model supplies deterministic candidate artifacts while still receiving actual image bytes.
- Produces: retained `target/test-flow-e2e/<scenario>/` workspaces and an evidence summary identifying which paths used real SUT/browser evidence versus model doubles.

- [ ] **Step 1: Write the failing end-to-end gate test**

```java
@Test public void approvedDocumentFlowsUnattendedAfterTwoGatesToRealApiAndWebEvidence() {
   FlowProbe flow = e2e.start("requirements.md", "prototype.png");
   assertEquals("AWAITING_REQUIREMENTS_APPROVAL", flow.state());
   assertThrows(ApprovalRequiredException.class, flow::designWithoutApproval);
   flow.resolveAndConfirmP0();
   flow.approveR(flow.currentRequirementsDigest());
   flow.designAndAudit();
   assertThrows(ApprovalRequiredException.class, flow::reviseWithoutHumanAuthorization);
   flow.reviseAs("reviewer");
   flow.approveT(flow.currentCasesDigest(), ExecutionPolicy.localApiAndWeb());
   FlowResult result = flow.resumeToCompletionWithoutFurtherHumanAction();
   assertTrue(result.realApiFormalEvidence());
   assertTrue(result.realWebFormalEvidence());
   assertTrue(result.finalSavedSourcesRan());
   assertNotNull(result.bugAndReportBundle());
}
```

Add explicit assertions for no execution before R/T, exact approval invalidation, unique counts/RTM/screenshots/failed steps/JSON+Markdown Bugs/HTML+XLSX reports and deferred mobile. The Web path must have no recording and use real DOM; the API path must include an approved product-red script that reaches formal rather than stalling for lack of green.

- [ ] **Step 2: Run the main end-to-end test to verify RED**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=LocalApiWebEndToEndIT -DTEST_FLOW_E2E=true test`
Expected: FAIL on the first incomplete integration point; browser/SUT startup errors must be distinguished from product assertion failures. A missing required browser is an explicit unmet acceptance prerequisite, not a skipped PASS.

- [ ] **Step 3: Implement minimal integration fixes and the failure matrix**

Add tests injecting product failure, script drift, environment interruption and inconclusive evidence independently in authoring and formal phases. Verify classification, verified/product-red transitions, shared repair limits, new-source formal evidence and Bug gating. Add release/history before Audit/T, complete/insufficient log+SQL+linkage, three independent Prompt contexts plus NOT_RUN, standalone `analyze`, and zero database/network/tracker/rule-library side effects.

- [ ] **Step 4: Run the full local acceptance matrix to verify GREEN**

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=LocalApiWebEndToEndIT,FailureInjectionMatrixIT,AuxiliaryEndToEndIT -DTEST_FLOW_E2E=true test`
Expected: PASS with retained evidence; `summary.json` explicitly distinguishes real API/Web execution, scripted model behavior and any capability not measured.

- [ ] **Step 5: Commit**

```bash
git add karate-ext/src/test/java/io/karatelabs/ext/testflow/e2e karate-ext/src/test/resources/test-flow-e2e
git commit -m "test: verify local API and web test flow" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```

### Task 7: Documentation, full regression and shaded-agent release verification

**Files:**
- Create: `docs/test-flow.md`
- Modify: `README.md` to link the built-in TestFlow user guide without changing unrelated content.
- Modify if `DistributionContractTest` proves a packaging omission: `karate-agent/pom.xml`.
- Modify: `docs/superpowers/specs/2026-11-09-test-flow-qa-workflow-design.md` status to record implementation verification results and remaining limits accurately.
- Create: `karate-ext/src/test/java/io/karatelabs/ext/testflow/release/DistributionContractTest.java`
- Create: `karate-ext/src/test/java/io/karatelabs/ext/testflow/release/DistributionJar.java`

**Interfaces:**
- Consumes: all prior plans, actual verification outputs and the existing `karate-agent` shade configuration (`ServicesResourceTransformer`, `ManifestResourceTransformer`, no `META-INF/karate/**` exclusion).
- Produces: user-facing start/resolve/approve/revise/resume/analyze/review/export instructions, explicit evidence meanings and limitations, plus reproducible release verification records.

- [ ] **Step 1: Write the failing distribution contract test**

```java
@Test public void packagedClasspathContainsCliProviderAndAllQaResources() throws Exception {
   DistributionJar agent = DistributionJar.locateBuiltAgent();
   assertTrue(agent.serviceProviders("io.karatelabs.cli.CliCommandProvider").contains("io.karatelabs.ext.max.MaxCliCommandProvider"));
   assertTrue(agent.contains("META-INF/karate/skills/test-flow/skill.md"));
   assertTrue(agent.contains("META-INF/karate/test-flow/resource-manifest.json"));
   assertTrue(agent.skillCatalogContainsAll30Entries());
}
```

The test must inspect the actual shaded JAR and invoke `test-flow --help`, not assume Maven resources imply distribution success. Document the exact Java/browser requirements, two human gates, analysis-only behavior, real/mock/model evidence, deferred mobile/performance and no tracker/SQL/external side effects.

- [ ] **Step 2: Build and verify RED before any missing packaging fix**

Run: `mvn -pl karate-agent -am -DskipTests package`
Expected: build succeeds, then `DistributionContractTest` fails if any service/resource/CLI entry is missing. Do not claim distribution verification from compilation alone.

Run: `mvn -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=DistributionContractTest test`
Expected: RED for any actual shaded-package omission; otherwise PASS is evidence that this contract was already satisfied, and a new negative fixture must prove the test can detect a missing resource.

- [ ] **Step 3: Apply minimal packaging/documentation fixes and run full verification**

Run: `mvn -pl karate-agent -am package`
Expected: all reactor tests and shaded package PASS.

Run: `jar tf karate-agent/target/karate-agent-2.1.5.RC1.jar | grep -E 'META-INF/karate/(skills|test-flow)/|META-INF/services/io.karatelabs.cli.CliCommandProvider'`
Expected: all six skills, TestFlow schemas/references/viewers/toolbox resources and provider descriptor listed.

Run: `java -jar karate-agent/target/karate-agent-2.1.5.RC1.jar test-flow --help`
Expected: exit 0 with `start,status,resolve,approve,revise,review,resume,analyze,export` usage and no missing-class/resource error.

Run: `mvn -pl karate-core -Dtest=HtmlReportWriterTest test`
Expected: existing core report regression PASS.

- [ ] **Step 4: Audit completion evidence and workspace**

Run: `git status --short`
Expected: only explicitly owned implementation/docs changes plus the pre-existing unrelated deletions/reference inputs; no staged unrelated file, generated run workspace or secret. Report every actual test command/result, any skipped optional reference/model check and all remaining capability limits. `COMPLETED`, business PASS, coverage READY, technical verified and analysis reviewed remain separate in documentation and final report.

- [ ] **Step 5: Commit**

```bash
git add docs/test-flow.md README.md docs/superpowers/specs/2026-11-09-test-flow-qa-workflow-design.md karate-agent/pom.xml karate-ext/src/test/java/io/karatelabs/ext/testflow/release/DistributionContractTest.java karate-ext/src/test/java/io/karatelabs/ext/testflow/release/DistributionJar.java
git commit -m "docs: verify and document built in test flow" -m "Co-Authored-By: Claude Code <noreply@anthropic.com>"
```
