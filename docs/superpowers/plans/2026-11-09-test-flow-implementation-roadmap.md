# Karate Agent Test Flow Implementation Roadmap

**Spec:** `docs/superpowers/specs/2026-11-09-test-flow-qa-workflow-design.md`

## Plan set

1. `2026-11-09-test-flow-01-core-and-intake.md` — durable flow state, secure artifacts, Markdown/image evidence, clarification, requirements approval, basic JSAPI/CLI.
2. `2026-11-09-test-flow-02-design-and-exports.md` — canonical cases, PRD/XMind design rules, read-only audit, case approval, deterministic JVM design exports.
3. `2026-11-09-test-flow-03-automation-and-evidence.md` — API/Web authoring, technical validation, formal execution, bounded repair, result joining, Bug drafts and execution reports.
4. `2026-11-09-test-flow-04-auxiliary-workflows.md` — analysis-only flows, regression/log/Bug/SQL/Prompt/linkage workflows, `analyze` and digest-bound `review`.
5. `2026-11-09-test-flow-05-integration-and-release.md` — complete skill resources, conditional protocol routing, security limits, shaded distribution and end-to-end verification.

## Dependency order

```text
01 Core and intake ──► 02 Design and exports ──► 03 Automation and evidence ──► 04 Auxiliary workflows ──► 05 Integration
```

Do not start a dependent plan before the interfaces and tests from its prerequisites are green. Within each plan, execute tasks in order and keep each commit limited to that task's listed files. Never use `git add -A` or `git add .`: the workspace contains unrelated staged deletions and untracked reference packages.

## Completion gate

The plan set is complete only when every task is checked off, each plan's final verification has passed, the full relevant Maven suites are green, the shaded `karate-agent` distribution exposes the new CLI/resources, and the final report preserves the distinction between business verdict, coverage readiness, technical validation and auxiliary review status. Native mobile, generic PDF/DOCX ingestion, automatic tracker writes, live SQL changes and autonomous release decisions remain excluded.
