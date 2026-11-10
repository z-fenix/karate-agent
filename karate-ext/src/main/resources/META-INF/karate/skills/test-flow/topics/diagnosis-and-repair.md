# Diagnosis and bounded repair

This topic covers step 8 of the TestFlow pipeline. **Diagnose is read-only.** Repair is a
**separate, explicit** operation that only follows an `automation-defect` diagnosis. Failure
analysis and script repair are two different phases: no execution, source write, model call,
database, tracker or external network action is implicit in `diagnose`, and no diagnosis is
implicit in `repair`.

The five classification values are exactly:

| classification | meaning and action |
|---|---|
| `product-defect-candidate` | a formal run has corroborated approved expected versus real actual behaviour; keep the failure and let R/T decide. |
| `automation-defect` | setup, fixture, navigation, locator, synchronization or test-data problem; the only classification eligible for protected repair. |
| `environment-blocker` | authorized target, provider, browser, network, account, dependency or permission is unavailable; block, never create a product Bug. |
| `requirements-review-required` | an approved expectation, requirement or oracle may be wrong; stop and return to R/T. |
| `inconclusive` | the evidence cannot distinguish the causes; keep the original failure and report what is missing. |

## Conservative diagnosis

A single signal is never proof. One **HTTP 5xx**, one **timeout**, one **locator** miss or one
**screenshot** alone stays `inconclusive`; these signals must be **corroborated** by the approved
expectation, a real SUT/provider actual value, the failed approved assertion, target/provider
provenance and exact run identity. Missing, changed, mock-only, model-only, oracle-only,
authoring-only, incomplete or non-terminal evidence stays `inconclusive`, never
`product-defect-candidate`.

- `sut-bug` can support `product-defect-candidate` only after that formal evidence threshold is met.
- `bot-misread` normally maps to `automation-defect` when a stable DOM/locator proof exists.
- `rules-wrong` that touches an approved business expectation becomes
  `requirements-review-required`. An independent auxiliary oracle is outside the restricted
  channel, so no automatic rule-library update is allowed.
- Logs, SQL, Bug context and linkage analysis may add evidence and hypotheses, but they never
  upgrade an inconclusive or environment outcome into a product Bug.

## Protected repair

Repair runs only for `automation-defect`. Product-defect candidates, environment blockers,
requirements-review-required outcomes and inconclusive failures cannot be repaired into green.
The guard allows only **setup, navigation, action locator, synchronization and
environment-reference** edits, using the canonical REST diff and the equivalent Web check guard.

Every repair must preserve the approved semantics. Any change to an **approved expectation**
(method, path, request body, status, business code or body literal), **assertion identity** or
assertion strength, `@req=` requirement/criterion anchor, scenario id, case id or **execution policy** is rejected with a stable finding and must return to R/T. Never delete or loosen an
assertion or rewrite `@req=` to make a run pass.

API `.feature` repair must not use `Harness.heal` (that healing path is UI JS only and is not an
API repair mechanism). Web repair stays desktop CDP/W3C only and keeps the approved canonical
protected projection. **Appium**, native mobile, arbitrary shell, external network/model calls,
tracker writes and automatic **rule library** changes are out of scope.

## One durable total budget

The **budget** is a single total per script: it is shared across **authoring** and **formal**
repair, across repaired **sourceDigest** changes, across callers and service instances, and
across a **process restart**. The **default 2** repairs per script comes from the T execution
policy; a new source digest creates a new formal eligibility key but never a fresh budget.

**Every attempt** is **persist**ed, including accepted, rejected and failed attempts, with
before/after digests, the diagnosis run, evidence references, findings and the remaining budget.
The budget ledger and attempt records are workspace-local; no secret value is written.

## Completion after an accepted repair

Acceptance is not completion. Every accepted repair must:

1. rerun **Task 4** exact **final-source** validation on the repaired saved bytes;
2. obtain new **Task 5** **formal evidence** for the repaired digest and approved case — an
   authoring green alone cannot overwrite a prior formal business result;
3. run the complete **eligible suite** **regression**, keeping blocked and unimplemented cases in
   the denominator and therefore the result at least **INCOMPLETE**;
4. disclose every **flaky** or incomplete outcome; the flaky/incomplete **disclosure** is part of
   the final evidence, and you must never rerun until a lucky green.

A repaired script that is still red is re-diagnosed on the new formal evidence; it is not promoted
to a product Bug merely because it failed again.

## Availability and honesty

Live external SUT/browser/model/network acceptance is **NOT_RUN**. If controlled live evaluation
is unavailable, report **EVALUATION_UNAVAILABLE** rather than treating a deterministic resource
check as model evidence. Deterministic local runners, drivers and fixtures are the only evidence
used here.
