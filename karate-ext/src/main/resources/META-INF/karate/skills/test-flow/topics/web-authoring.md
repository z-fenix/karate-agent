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
approved case and policy. `RecordingAuthoringAdapter.canAuthor(recordingRunId)` must return true:
the transcript must contain actual replayable `human_action` events, its exact bytes must still
match the recording evidence, and the recorded case/definition digest, flow, host and desktop
provider must match the current authorization. **Never fabricate** a recording id or a transcript,
never reuse a stale recording, and never substitute a static prototype or markup for a recording.
Only a validated recording may call `Harness.author` through its JSAPI. A missing or rejected
recording blocks the case instead of inventing evidence.

### 2. Direct approved-design authoring

With no recording, use direct approved-design → Robot/bot authoring: read the **real DOM/page** in
the authorized environment, then write a deterministic `checks/*.js` Karate Web check. Static
prototype images and markup are **not proof** of a real page, its navigation or its locators — a
prototype button or a guessed URL is not executable evidence. Do not force a prototype into a fake
recording, and do not use `markup` or `app-authoring` as a substitute for a Web test.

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

## Deterministic saved source and clean replay

- Write only `automation/checks/<caseId>.js` in the flow workspace, atomically and confined. The
  manifest `sourceDigest` must be the exact SHA-256 of the final saved bytes.
- Saved checks are replayed deterministically by Robot/Check with a **clean reset** and **no LLM at
  replay time**. Use only the restricted `bot`, `Robot.step`, `match` and `bot.screenshot`
  bindings; a check must not call `Robot.success`/`Robot.failure`, `Harness`, shell or network
  tools.
- Authoring leaves `automationStatus=implemented` and `technicalValidation=not-validated`. It never
  claims `verified-green` or `validated-product-red`, and never writes the business `执行结果`.
  Task 4 owns final-source technical validation and the product-red/automation-defect distinction.

## Writes and secrets

Write only into the approved flow workspace (`automation/checks/` and
`automation/evidence/`). Reject path traversal and symbolic-link escapes, publish atomically and
verify the read-back bytes. Secrets stay explicit `secret://` references; never write or echo a raw
credential value. Do not touch approvals, flow state, source, journal or any execution projection.
