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
approved flow, approved case, approved definition digest and policy. The recording must be a stopped
recording in the reserved product run store: the recording flow writes
`runs/<id>/recording-catalog.json` when the recording itself stops (the parent live run may still be
running), binding `flowId`, `caseId`, `approvedCaseDigest`, `target`, desktop `provider`, the exact
transcript/meta SHA-256 and sizes, and the replayable-action count. The channel-owned
`RunStoreRecordingCatalog` accepts only that stopped marker whose harness `meta.json` and transcript
bytes agree and whose every URL stays inside the approved policy. The marker also binds a stable
metadata projection (the non-binding run identity/capture fields), so a stale or tampered
`meta.json` fails closed even when the flow/case/digest fields are unchanged. Production binds the
run through `Harness.startRecord(name, binding)` / `Recording.start({flowId, caseId,
approvedCaseDigest, target, provider})`; fixture-written metadata is never trust. There is no
public self-binding seam; `RecordingAuthoringAdapter.canAuthor` requires the exact
flow/case/digest binding and `plan(runId)` returns the validated replayable actions.
**Never fabricate** a recording id, transcript or binding, never reuse a stale recording, and never
substitute a static prototype or markup for a recording. Validated recording actions are replayed
through the channel-owned driver and feed the same approved-case-driven canonical generator:
`Harness.author` is optional and must never invent source or oracles. A pre-existing check is
refused, and any explicitly staged harness output stays inside the flow workspace and is restored on
failure. Call the normal service as `TestFlowService.authorWeb(flowId, recordingRunId)`: a generic
or unbound recording blocks the case instead of falling back to direct capture.

### 2. Direct approved-design authoring

With no recording, use direct approved-design → Robot/bot authoring through the normal post-T
authoring service (`TestFlowService.authorWeb(flowId)` / `WebAuthoringService`), which opens and owns
the desktop Robot `Bot` and wires the restricted `Web` extension to the same channel-owned session.
The channel drives the existing BotDriver/Robot session, obtains the **real DOM** and value text with
the driver's own `bot.text(locator)` API (value-only regions never appear in `look()`), reached URL,
stable locators and PNG screenshots itself, then writes a deterministic `checks/*.js` Karate Web
check and replays it through the real restricted `Check.run` stage with a clean reset. Static
prototype images and markup are **not proof** of a real page, its navigation or its locators, and
are not executable evidence. Do not force a prototype into a fake recording, and do not use
`markup` or `app-authoring` as a substitute for a real desktop Web test in `checks/`. A
caller-authored DOM/text/provenance map or a `driverSession` in `ChannelContext` is never accepted;
the channel-owned constructor session is authoritative. The service checks eligibility before
opening a browser, reuses one owned browser across the selected batch, closes and removes its
per-batch scratch directory in `finally`, and isolates a per-case failure as a blocked
result/manifest instead of aborting the whole batch.

The approved canonical case is the only source of business expectations (assertion ids and exact
expected values). Pin each assertion's stable locator in the approved plan, for example
`ASSERT-001 text "Paid" at "#order-status"`; locator identity is independent of the expected text,
so a consistent product-red page still has a stable element. The real page supplies navigation
evidence, observed text and screenshots. If a stable locator does not exist for an approved
assertion, mark the case `automation.candidate=blocked` with the reason; never guess a locator and
never replace it with markup. Prefer durable `#id` or `[data-testid=...]`/`[name=...]` locators.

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
- The page is captured once under the flow lock and the exact same source/evidence is reused for
  review and publication. Publication requires actual clean-reset Check replay evidence: the driver
  reset must have returned successfully (a reset exception is recorded and blocks publication), at
  least one approved assertion must have executed, and navigation must have reached the approved
  target. A failed reset can never publish or report `cleanReset=true` or a passed terminal state.
  Authoring evidence records the real executed expected/actual assertion outcomes and keeps
  `automationStatus=implemented`, `technicalValidation=not-validated`; Task 4 owns final-source
  technical validation and the product-red/automation-defect classification. Never mark a captured
  or simulated evaluation as settled/executed proof.
- Screenshot paths returned by the driver are normalized and containment-checked under the exact
  capture run's `runs/<captureRunId>/screenshots/`; a path from another run, a traversal, a
  non-PNG or a digest/size mismatch is rejected.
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
