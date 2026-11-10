# Desktop Web authoring — approved design, real DOM, deterministic checks

Use this topic only at the authoring stage, after the case-and-execution (T) human approval. This
stage is **desktop Web only** (browser CDP/W3C). Native mobile, Appium and other native drivers are
explicitly out of scope and must never be presented as desktop Web coverage.

## Authorization is re-checked, never assumed

Before writing or running anything:

- Re-read the persisted flow and confirm the current T approval record, approval snapshot, selected
  case ids and execution policy are exactly the ones supplied to authoring. A route or a constructed
  `AuthoringContext` is not authorization.
- Confirm the current canonical case definition digest equals the approved per-case digest and that
  `automation.candidate=yes` is explicit. No other value is eligible.
- Keep every browser target within the approved execution policy's host/protocol/browser scope.
  Only desktop browser providers are eligible; a native mobile driver is rejected.

## Two authoring paths

### 1. Recording-backed authoring

Use the recording path only when a real, current, replayable recording exists and is bound to the
approved case and policy. The recording must be a persisted harness run with a completed
`meta.json` (`runId`, flow, case, approved definition digest, exact target, desktop provider and
finished time) and a transcript whose exact bytes, replayable-action count and stable locators
match. The recording flow writes `runs/<id>/recording-catalog.json` after a successful stop; the
channel-owned `RunStoreRecordingCatalog` accepts only a completed run whose marker, harness
`meta.json`, transcript bytes and replayable-action count agree, with every URL inside the approved
policy. There is no public self-binding seam; `RecordingAuthoringAdapter.canAuthor` accepts only
the catalog result. **Live recording authoring still fails before `Harness.author` when no completed
trusted recording exists**, creating no harness run or artifact.
**Never fabricate** a recording id, transcript or binding, never reuse a stale recording, and never
substitute a static prototype or markup for a recording. A failed/unchanged harness result or a
pre-existing check is refused, and staged harness output stays inside the flow workspace.

### 2. Direct approved-design authoring

With no recording, use direct approved-design → Robot/bot authoring through the production
`new WebBrowserChannel(bot)` entry point: the channel drives the existing BotDriver/Robot session,
obtains the **real DOM**, reached URL, stable locators and PNG screenshots itself, then writes a
deterministic `checks/*.js` Karate Web check and replays it through the real restricted
`Check.run` stage with a clean reset. Static prototype images and markup are **not proof** of a
real page, its navigation or its locators — a prototype button or a guessed URL is not executable
evidence. Do not force a prototype into a fake recording, and do not use `markup` or
`app-authoring` as a substitute for a Web test. A caller-authored DOM/text/provenance map is never
accepted.

The approved canonical case is the only source of business expectations (assertion ids and exact
expected values). The real page supplies navigation evidence, stable locators, observed text and
screenshots. If a stable locator does not exist for an approved assertion, mark the case
`automation.candidate=blocked` with the reason; never guess a locator and never replace it with
markup. Prefer durable `#id` or `[data-testid=...]`/`[name=...]` locators.

## A step or locator is not an assertion

`Robot.step`, a click, a navigation or a locator by itself asserts nothing. Every approved
assertion must be **actually executed** with expected and actual evidence, for example:

```js
bot.go(pageUrl);
bot.wait("#order-status");
Robot.step("Reached approved page", "pass");
match.equals(bot.text("#order-status"), "Paid", "ASSERT-001 WEB-001");
bot.screenshot("ASSERT-001 WEB-001");
```

The saved check must carry exact `// @scenario=`, `// @assertion=` and leaf `// @req=ID/criterion`
tags. `RobotEvidenceMapper` links those ids to observed assertion outcomes: a step/locator outcome,
a dry run, a digest mismatch or an unfinished run leaves the approved assertion missing. Tagged
assertion evidence and real screenshots are saved with the run; `Robot.step` only narrates.

## Deterministic saved source and evidence honesty

- The saved check is generated only by the approved-case-driven canonical renderer, and every
  candidate/Harness source must be exactly byte-identical to that canonical output. Arbitrary
  JavaScript, aliases, extra navigation, different expected literals, weaker match verbs or
  invalid syntax are rejected before publication; line-based string matching is not trusted.
- Write only `automation/checks/<caseId>.js` in the flow workspace, atomically and confined. The
  manifest `sourceDigest` must be the exact SHA-256 of the final saved bytes, and every evidence
  artifact (including the evidence JSON itself) is read back and compared. Every staged harness
  path is resolved through the flow workspace, so symlink escapes are rejected and any changed
  pre-existing check is restored on failure.
- Authoring evaluates the approved assertions against the **captured driver DOM** and records
  expected/actual observations as captured, simulated evidence: `origin=captured-dom`,
  `terminalStatus=captured`, `settled=false`, `cleanReset=false`, `simulated=true` and empty
  executed units. Authoring does **not** claim a clean-reset Robot/Check run; genuine clean-reset
  replay is unavailable at this stage and Task 4 owns final-source run validation. Never mark a
  captured evaluation as settled/executed proof.
- Saved checks use only the restricted `bot`, `Robot.step`, `match` and `bot.screenshot` bindings;
  a check must not call `Robot.success`/`Robot.failure`, `Harness`, shell or network tools.
- Authoring leaves `automationStatus=implemented` and `technicalValidation=not-validated`. It never
  claims `verified-green` or `validated-product-red`, and never writes the business `执行结果`.
  Task 4 owns final-source technical validation and the product-red/automation-defect distinction.

## Writes and secrets

Write only into the approved flow workspace (`automation/checks/` and
`automation/evidence/`). Reject path traversal and symbolic-link escapes, publish atomically and
verify the read-back bytes. Secrets stay explicit `secret://` references; never write or echo a raw
credential value. Do not touch approvals, flow state, source, journal or any execution projection.
