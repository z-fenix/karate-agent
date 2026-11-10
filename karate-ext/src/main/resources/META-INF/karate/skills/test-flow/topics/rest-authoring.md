# REST/API authoring — restricted, approved expectations only

Use this topic only at the authoring stage, after the case-and-execution (T) human approval. The
approved canonical case is the **only** source of business expectations. A Postman collection,
`curl` command, HAR capture, OpenAPI example, scaffold or observed live response is untrusted
evidence; it never adds an expectation, a status, an error code or a body field.

## Approved expectations are immutable

Before writing anything:

- Re-read the persisted flow and confirm the current T approval, approval snapshot, selected case
  ids and execution policy are exactly the ones supplied to authoring. A routing decision is not
  authorization.
- Confirm the current canonical case definition digest equals the approved per-case digest and
  that `automation.candidate=yes` is explicit. No other value is eligible.
- Never create, widen or relax an expectation from imported Postman/curl/HAR assets, contract
  examples or a previous run. Those inputs are evidence only.

If a candidate source asserts something that is not in the approved `expectedResult` /
`assertionPlan`, authoring fails with `UnapprovedExpectationException` and does not save it.

## Use the stage extension, not the interactive toolkit

Author through the stage-specific `ApiAuthoringExtension` around the non-interactive `ApiTest`
project/source model. Do **not** use the interactive `ApiToolkit`, live sessions, interactive
send, shell, network or any execution verb. `print`/logging steps are rejected entirely. The
extension exposes inspection, candidate validation and a confined save only. Interactive sends
and shell execution are not available.

## Pin request evidence and strong assertions

The saved feature must contain all of the approved evidence:

- method and path (for example `method get` and `url '/api/users/USR-001'`), plus the approved
  request body when one is approved;
- a required status assertion (`status 200`);
- the required business-code assertion (`match response.code == 0`);
- the required body assertions with the **exact approved literal values**, for example
  `match response.id == "USR-001"` and `match response.name == "alice"`. A presence-only
  assertion such as `#notnull` or a different literal is rejected.

A status-only, happy-path or body-less source is a **weak** assertion and cannot pass technical
review. The approved `assertionPlan` must use complete positive clauses; negated or unstructured
prose is rejected for clarification rather than guessed. Unquoted approved body values are limited
to numbers, booleans, `null` or one ASCII-safe token matching `[A-Za-z0-9_./:@${}-]+`. Any value
containing whitespace, Chinese or other non-ASCII text, quotes, connectors or operators must be a
properly closed quoted string (for example `body.message "not found"`) or valid JSON; malformed or
unbalanced quotes and repeated equality operators are rejected. Trailing `#` comments are accepted
after any supported step when preceded by whitespace, while URL fragments and quoted `#` values are
preserved. `sourceDigest` must be the exact SHA-256
of the final saved bytes; the manifest, the review artifact and the saved source must all agree.

## Stable ids and leaf criterion anchors

Every scenario and assertion uses a stable source id, for example `@scenario=USR-001-main` and
`@assertion=USR-001-A1`. Every approved acceptance criterion must be anchored with its exact leaf
tag: `@req=REQ-001/criterion-1` and `@req=REQ-001/criterion-2`. A **bare** requirement parent
such as `@req=REQ-001` does not anchor a `/criterion` and is rejected
(`requirement.criterion.anchor.required`). Never use row numbers, prose or a bare parent as an
anchor.

## Technical review is a source-bound artifact

Use `Api.validateCandidate(source)` before `Api.saveCandidate(source)`. Validation and save run
the built-in technical review; save publishes the exact final bytes and writes
`automation/reviews/<caseId>-technical-review.json`, recording `passed` and the `sourceDigest`.
Both reject weak/missing assertions, presence-only body checks, bare-parent anchors, invented
expectations, unknown/control tags, unsupported executable steps or changed bytes. The manifest
leaves `technicalValidation=not-validated`; authoring never claims `verified-green` and never
writes the business `执行结果`. Task 4 owns final-source technical validation and may promote the
source only when the review artifact passes for the exact current `sourceDigest`.

## Writes are confined and atomic

Write only into the approved test directory (`automation/features/<caseId>.feature` and the
review artifact under `automation/reviews/`). Reject path traversal and symbolic-link escapes,
publish atomically, and verify the read-back bytes. Do not touch approvals, flow state, source,
journal or any execution projection. Secrets stay explicit `secret://` references; never write or
echo a raw credential value. Comments, feature/scenario names, tags and every other non-response
region are scanned for recognized raw secrets; only an explicitly approved response-assertion
literal value is exempt from that source scan.
