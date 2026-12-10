# Built-in TestFlow user guide

The v24 LIVE run passed all 46 application cases on 2026-12-10. Both the original evidence and the independently restored archive passed the offline release gate. The archive checksum, restoration commands and release verification procedure are in the [evaluation guide](test-flow-skill-evaluation.md#independent-v24-scope).

TestFlow turns **explicit Markdown product requirements and local prototype images** into clarification, audited test designs, authorized REST/API and desktop-Web automation, saved execution evidence, local Bug drafts and offline reports. It is a Java control plane, not an instruction to let a model approve or execute its own plan.

**Historical pre-v11 verification status (2026-11-13):** the then-current candidate passed the normal seven-module offline package (1519 tests, 0 failures/errors, 1 existing opt-in skip), actual shaded-JAR distribution contract (7 tests), and explicit current-code local API/desktop-Web/failure/repair E2E selection (32 tests, no skips). Native REST reports, Web CDP/DOM/PNG, exact saved-source/approval receipts and independent formal runs were authenticated. These mechanical checks do not establish model quality. The latest **host-composition-v10** LIVE evaluation completed **46 pairs / 92 current records: 48 fresh own records + 44 source-owned baseline carries**, but is **FAIL: 40 application PASS, 6 VIOLATION**. It measured guidance-before-host composition and the two versioned evaluator fields; four prior failures passed but five prior PASS applications regressed. The once-only operation ended; **266/276** requests are reserved and the remaining numerical 10 confer no retry or successor authority. Overall product acceptance remains **INCOMPLETE**. The JAR is a runnable candidate, not an accepted release. See [the evaluation status and boundaries](test-flow-skill-evaluation.md). This is a post-observation status-only documentation amendment; the tested/reviewed source freeze remains a historical identity, not the hash of these updated guide bytes.

The uncommitted semantic-role evaluator revision and fresh-only `full-independent-v11` collector are a separate, **unmeasured and nonactivated** implementation. Human approval is conditional266 inherited/max94 new/ceiling360 only, not permission to dispatch. The historical FAIL above is unchanged; final whole-reactor/JAR verification, independent review, actual preflight and separate activation of this new revision remain controller work.

## Prerequisites and boundaries

- Java **21 or newer**. Use the built `karate-agent` shaded JAR, not `original-*.jar`. The current reactor version is `2.1.5.RC1`; adapt the path when the project version changes.
- A writable, trusted project root and explicit `.md` input files inside it. Local PNG/JPEG image references are indexed with path, hash, dimensions and inspection status. Missing/unreadable/unsupported images remain evidence gaps. A vision-capable stage receives **actual image bytes in the visual channel**; mentioning an image filename is not visual inspection.
- Clarification/design/authoring stages need an operator-authorized provider/model and its existing provider setup. `--provider` / `--model` select that setup; they do not confer permission to contact a provider. `status`, inspect-only `--help` and static auxiliary analysis do not need a model request. Do not put secret values in documents, command arguments or approvals.
- Real automation needs the approved target already available and explicitly authorized. TestFlow does not provision a user's external SUT from these examples.
- Runner evidence requires a workspace filesystem with secure directory handles, POSIX permissions and local hard links. TestFlow checks these capabilities before dispatching a suite.
- Desktop Web uses an installed Chrome/Chromium executable (standard discovery or `KARATE_CHROME_EXECUTABLE`). The current owned launch uses a **fresh isolated profile and a visible browser**, so it needs a usable display/session. It does not attach to your ordinary browser: a nonempty `KARATE_CDP_URL` is refused. No browser installation/download is performed by TestFlow. Only its exact owned launch/profile is settled and cleaned up.
- This phase is REST/API plus desktop Web, not native Android/iOS. Native mobile is `deferred-mobile`; no Appium is included. Performance without a separately approved engine is `notMeasured`, not a measured smoke-test substitute.
- No production Python, Node or Bash sidecar is required. Shell snippets below are an optional way to invoke Java, not a new runtime dependency.

## Start and inspect

These are **operator templates**, not a runnable sample product or permission to make network calls. Replace paths, case/question IDs, policy and reviewed digests with your own actual artifacts. Never paste placeholders into an approval.

```sh
JAR=/absolute/path/to/karate-agent-2.1.5.RC1.jar
ROOT=/absolute/path/to/your-project
FLOW=checkout-qa

java -jar "$JAR" test-flow --help
java -jar "$JAR" test-flow start "$FLOW" --root "$ROOT" \
  --document docs/product.md --provider '<authorized-provider>' --model '<authorized-model>'
java -jar "$JAR" test-flow status "$FLOW" --root "$ROOT"
```

`--document` accepts comma-separated explicit Markdown paths; `--auxiliary` accepts explicit supplementary inputs. Paths are resolved within the project for intake. Remote images are **not fetched by default**. An empty document selection waits for input and lists candidates; it never picks a repository sample. To supply input to a flow still waiting in `INTAKING`, repeat `start` with its ID and explicit documents; this is not a way to overwrite a later-stage flow.

The workspace is `ROOT/test-flows/FLOW/`. `flow.json` is the durable state; model prose is not. Inspect `state`, `blockers`, `pendingInput`, `requirementsDigest`, `canonicalCasesDigest`, `casesDigest` and approval-current flags from `status`. Resolve evidence gaps before proceeding; a zero exit code from a control action is not a business PASS.

## Human gate R: clarify and confirm the exact requirements

Review `source/` manifests, `clarification/clarification-report.{json,md}`, resolutions and `requirements/ledger.md`. Observed visual facts and interpretations are separate: a static prototype cannot prove a real locator, URL, API status or navigation transition.

A question can be `open`, `answered` or `confirmed`. **Answering alone does not close P0.** Each P0 needs the raw product answer, confirmation and a nonempty basis. Use actual question IDs from the report.

```sh
java -jar "$JAR" test-flow resolve "$FLOW" --root "$ROOT" \
  --action ANSWER --question-id Q001 --product-answer '<actual product answer>' --actor '<human>'
java -jar "$JAR" test-flow resolve "$FLOW" --root "$ROOT" \
  --action CONFIRM --question-id Q001 --product-answer '<actual product answer>' \
  --basis '<reviewed evidence or product decision>' --actor '<human>'
java -jar "$JAR" test-flow status "$FLOW" --root "$ROOT"

# Only at AWAITING_REQUIREMENTS_APPROVAL, after reviewing that exact digest.
java -jar "$JAR" test-flow approve "$FLOW" --root "$ROOT" \
  --actor '<human>' --origin cli --expected-digest '<requirementsDigest just reviewed>' \
  --comments '<review record>'
java -jar "$JAR" test-flow resume "$FLOW" --root "$ROOT" \
  --provider '<authorized-provider>' --model '<authorized-model>'
```

The illustrated `resume` is **one durable state dispatch**, not a background worker and not a pump-to-terminal. Immediately after R it may only hand off to `DESIGNING`; design has not run yet. Inspect `status`, then repeat `resume` to perform design/audit until the case-review/T gate. Do not auto-confirm questions, revisions or either approval.

Where applicable add `--accept-risk Qnnn,...` for the actual P1/P2 risks and `--accept-exclusion ID,...` for actual exclusions/evidence gaps. These are explicit decisions, not blanket suppression. R requires admissible clarification and non-L0 design evidence. Requirements lint, `can_generate_test_cases`, confirmed answers, `@status=approved`, a Git commit or a model saying “approved” are **not R**.

Approvals are immutable SHA-256-bound snapshots with external actor, origin and time. The trusted external control action is recorded; it is not a claim of enterprise identity authentication. Changed requirements/evidence interpretation/accepted risks invalidate R and T and return the flow to the relevant gate.

## Design, read-only audit and authorized revision

New canonical documents use `karate-test-flow-canonical-cases/v2`. When the associations are known, supply `metadata.traceLinks` alongside the case's `requirementCriteria`, `testPointIds` and `assertionPlan`. Each link identifies one criterion, one point and the planned assertions supporting that pair. For example, two independent associations are recorded as:

```json
{
  "traceLinks": [
    {"requirementCriterion": "A", "testPointId": "X", "plannedAssertions": ["check A"]},
    {"requirementCriterion": "B", "testPointId": "Y", "plannedAssertions": ["check B"]}
  ]
}
```

Use exact entries from the three case-local lists. An explicit mapping must cover all declared entries and contain each criterion/point pair once. The designer and reports preserve the supplied associations through export and authorized revision. V1 documents and legacy cases with ambiguous many-to-many lists retain their individual references with the unresolved dimension empty. Execution evidence and its stable assertion IDs are recorded separately from these design-time plans.

Design produces one canonical case source, not separate duplicate API/UI/XMind case universes. Formal and candidate cases remain separate; a candidate has a nonempty gap. L0 cannot produce formal cases; L1 does not silently become L2. Audit is read-only and reports `可执行`, `修订后可执行`, `不可执行` or `证据不足`.

Review `design/canonical-cases.json`, candidate gaps, traceability, automation policy, `case-audit.{json,md}` and design exports. Eight human-facing columns are case ID, module, title, preconditions, steps, expected result, priority and execution result. The first seven are definitions; execution results are separate projections. Counts use **unique case IDs**, not sheets, automation views or scenario counts.

For a requested revision at `AUDITING`, `AWAITING_CASE_REVIEW` or the recoverable `CASE_REVISING` state, prepare an explicit JSON file with this shape. `replacement` must be a complete canonical case, including its preserved metadata/source links, not a patch:

```json
{
  "revisions": [
    {
      "oldCaseId": "<existing case ID>",
      "newCaseId": "<new unique case ID>",
      "changeReason": "<human-authorized correction>",
      "replacement": {
        "caseId": "<same new unique case ID>",
        "module": "<actual module>",
        "title": "<single test intent>",
        "preconditions": "<actual preconditions>",
        "steps": "<evidence-supported steps>",
        "expectedResult": "<approved expectation>",
        "priority": "P1",
        "executionResult": "未执行",
        "caseSet": "formal",
        "gap": null,
        "metadata": {"<preserve actual metadata keys>": "<actual values>"}
      }
    }
  ]
}
```

```sh
java -jar "$JAR" test-flow revise "$FLOW" --root "$ROOT" \
  --revision-file "$ROOT/review/case-revision.json" --actor '<human>' --origin cli \
  --expected-digest '<canonicalCasesDigest just reviewed>' --reason '<reason>'
java -jar "$JAR" test-flow status "$FLOW" --root "$ROOT"
```

`revise` uses **canonicalCasesDigest**, not the policy-bound T `casesDigest`. It records old→new IDs/reasons/digests and reruns audit. Do not edit definitions behind an approval or relabel candidate cases as executed. Evidence insufficiency returns to clarification; a change to case definitions, requirement links, oracle, selection or execution policy invalidates T and requires audit/approval again.

## Human gate T: select cases and authorize execution

T needs current R, an admissible current audit, explicit dispositions for warnings/candidates and a **nonempty exact formal-case selection**. Review the whole selected denominator, including items that may remain blocked/unimplemented. Unselected, excluded, candidate, deferred-mobile and performance-notMeasured items must remain visible, not disappear to improve coverage.

First request a policy-bound digest. The following is a **read-only local-policy illustration** only; it assumes the listed cases and a local target have actually been reviewed. Use your own case IDs/environment/hosts/roles. Keep every selection/policy option identical between `status` and `approve`:

```sh
java -jar "$JAR" test-flow status "$FLOW" --root "$ROOT" \
  --select-case '<formal-api-id>,<formal-web-id>' --target-environment owned-local \
  --allowed-host 127.0.0.1 --protocol http,rest --browser chrome \
  --account-role anonymous-local-reader --mock-policy none --max-retries 0 --max-repairs 2

# Read the policy-bound casesDigest and exact reviewed snapshots before approval.
java -jar "$JAR" test-flow approve "$FLOW" --root "$ROOT" \
  --actor '<human>' --origin cli --expected-digest '<casesDigest just reviewed>' \
  --select-case '<formal-api-id>,<formal-web-id>' --target-environment owned-local \
  --allowed-host 127.0.0.1 --protocol http,rest --browser chrome \
  --account-role anonymous-local-reader --mock-policy none --max-retries 0 --max-repairs 2 \
  --comments '<selection, policy and review record>'
```

When needed, also specify `--accept-audit-finding ID,...` and `--accept-candidate ID,...` for the actual findings/candidates and their nonempty gaps. Requirement/scope exclusions are reviewed and explicitly accepted at R, not silently added at T. Use `--secret-ref` for **references**, never values. Real-data writes and cleanup need explicit case-level `--allowed-write-case` / `--allowed-cleanup-case`; absence is not implicit authorization. Do not expand hosts, protocol, account, browser or target while executing. CLI ceilings default to zero when omitted, so set the intended retry/repair policy explicitly; this example authorizes at most two repairs and no retries, not an unlimited healing loop.

## Resume: final saved source → technical verification → independent formal run

```sh
java -jar "$JAR" test-flow resume "$FLOW" --root "$ROOT" \
  --provider '<authorized-provider>' --model '<authorized-model>'
java -jar "$JAR" test-flow status "$FLOW" --root "$ROOT"
```

After T, the coordinator can author, verify the **final saved bytes**, perform the full eligible dry-run, execute independently, diagnose, attempt only supported bounded repairs and publish local reports without a third routine human gate. It cannot bypass a stale R/T, invent missing automation or expand the approved scope.

Both CLI `resume` and JS `TestFlow.resume(flowId)` perform **one durable dispatch per call**. The first call after T may only return `AUTHORING`, before any authoring work. Nothing continues in the background after that command exits. Repeat `resume` and inspect `status`; a successful dispatch/exit code is neither workflow completion nor business PASS.

A controller may drive **only the already approved post-T scope** unattended. The following is pseudocode over the shipped operations/`status` fields, not a new CLI flag, worker or runtime dependency. Choose an explicit dispatch/time budget appropriate to the approved work; do not restart the loop automatically when a bound is reached.

```text
require status(FLOW).requirementsApprovalCurrent and status(FLOW).casesApprovalCurrent
set maximumDispatches = 20 and an operator-chosen wall-clock deadline
repeat at most maximumDispatches, while before that deadline:
    before = status(FLOW)
    stop and hand back to the operator if:
        state is COMPLETED, FAILED or BLOCKED
        state is INTAKING, CLARIFYING, AWAITING_CASE_REVIEW or CASE_REVISING
        an approval-current flag is false, or pendingInput is nonempty
    perform one resume(FLOW) using the already authorized stage/provider setup
    stop on any command error / APPROVAL_REQUIRED response; do not retry blindly
    after = status(FLOW)
    stop if after.version <= before.version (no durable progress)
    stop if after.state == before.state (inspect rather than spin within a stage)
    inspect blockers; if they require input or prohibit the next dispatch, stop
on budget/deadline exhaustion: stop, retain status/blockers and request operator inspection
```

`AWAITING_REQUIREMENTS_APPROVAL` with current R and `AWAITING_CASE_APPROVAL` with current T are handoff states: one explicit resume can advance them. Without those approvals they are hard human stops. For the pre-T design/audit segment, use the same bounded repeated-resume/status discipline manually after R, stopping at review/T; **never put `approve`, `resolve --action CONFIRM` or `revise` in an unattended driver**. Resuming a completed flow does not rerun the product tests. Read the separate business verdict and evidence gaps after lifecycle completion.

- `verified-green`: the exact saved source ran green with required executed assertions. This is **technical verification**, not business PASS.
- `validated-product-red`: a technically supported approved business assertion failed during authoring. It permits an independent formal confirmation; it is not green verification, business FAIL or a Bug by itself.
- Formal green may overturn the provisional authoring-red conclusion. Formal red requires a diagnosis using **that formal run's** evidence, not inherited authoring conclusions. Authoring and formal outcomes are independent.
- A terminal product-red confirmation consumes its `(case, approved-case digest, source digest, assertion digest)` eligibility. Do not rerun the same consumed combination to fish for green. A new legitimately repaired source needs fresh validation and remains under cumulative budgets.
- Settled completed formal operations, including a crash after durable completion, are authenticated and reused on resume/export. An ambiguous started-but-unsettled operation is **BLOCKED** rather than guessed complete or blindly replayed.
- Blocked/unimplemented/partially executable selected cases stay in the denominator and cannot become PASS because other units are green. Dry-run/authoring/mock/model/oracle evidence never becomes formal SUT proof.

### Current diagnosis and repair are deliberately narrow

Native helper repair supports only the **exact corroborated stale WAIT / same-selector wait-removal** case. It authenticates the owned operation and receipts; it is not general locator healing, arbitrary script repair or permission to change an oracle. Assertions, approved expectations, requirement tags and case/assertion mappings remain protected. Unsupported failures stay blocked/inconclusive or return to R/T; retry/repair limits do not make an unsupported repair supported.

Native environment diagnosis supports only an **exact owned local REST typed connection-refusal proof**, with source/attempt/selection/configuration/approval/native-receipt binding. It is diagnostic-only: business **INCOMPLETE**, no executed business assertion fabricated, no Bug. Unknown errors, message-only “connection refused”, timeouts, base-only or contradictory exception chains are **not** this capability. HTTP 500 alone also cannot establish a product defect.

## Read the results without conflating verdicts

| Field or evidence | Meaning — not a substitute for another row |
| --- | --- |
| Lifecycle `COMPLETED` | Workflow/report work completed; not a product release decision. |
| Business `testVerdict=PASS` | Every selected formal case has complete real SUT/provider assertion evidence and no integrity gap. |
| Business `FAIL` | At least one formal case has a diagnosed supported product failure; incomplete cases are still disclosed. |
| Business `INCOMPLETE` | Required execution/evidence is blocked, absent, unimplemented or unverifiable without a higher-priority FAIL. |
| Coverage `READY/CONDITIONAL/NOT_READY` | Authenticated Requirement readiness, not invented TestFlow coverage. `NOTCOVERED`, zero selection and missing assertions are gaps, not Bugs. |
| Technical `verified-green` / `validated-product-red` | Saved-source verification outcomes, not business results. |
| Analysis `reviewed` / Prompt confirmed | Human review of a digest-bound local report, not execution, SQL, tracker or release permission. |

Native Karate HTML/JUnit is linked/copied **only when a real Runner produced it**. WebCheck, DOM snapshots and PNG screenshots are separate native Web evidence, not synthetic Runner reports. Missing/unverifiable receipts, mismatched digests and unavailable evidence are explicit gaps; a filename or model claim cannot repair them.

Native report export preserves safe attachment bytes and checks their local links. Active attachments and pages that would render them remain in the original run evidence. Re-export replaces a native output directory only when its publication receipt accounts for the existing files. Use a fresh report destination for legacy or manually modified output directories.

A standard local Bug draft needs current R/T, the exact final source, approved expectation, actual observed SUT/provider result, failed assertion and terminal **independent formal** proof, plus a supported product-defect diagnosis. External Bug text, logs, library matches, historical runs, mocks, models and authoring red cannot supply that authority. Standard drafts are JSON plus `bugs/BUG-*.md`, with `status=draft`, severity/priority `UNTRIAGED` unless separately triaged. Failures that do not qualify are disclosed without generating a product Bug.

## Auxiliary analysis and digest-bound review

Standalone analysis creates an analysis-only flow (`NEW → ANALYZING_AUX → REPORTING → COMPLETED`, or blocked/failed). It has **null R/T/run references, `caseIds=[]`, null business verdict and no automation**. `analyze` selects one of `regression`, `log`, `bug`, `sql`, `prompt`, `linkage`; it does not implicitly call a model, DB, tracker or remote service.

For example, save explicitly supplied SQL text as `ROOT/review/sql-input.json`:

```json
{
  "sql": "SELECT * FROM orders",
  "tables": ["orders"],
  "business_scene": "user-supplied query for static review",
  "environment": "offline-review",
  "version": "supplied-input-v1",
  "has_explain": false
}
```

This is illustrative input, **not** observed table size, schema, runtime plan or defect evidence. Missing DDL/indexes, data volume and plan must stay missing; `EXPLAIN` is only accepted as supplied text, never executed.

```sh
# Omitting the flow ID creates a standalone analysis-only workspace.
java -jar "$JAR" test-flow analyze --root "$ROOT" --workflow-kind sql \
  --trigger-origin user_supplied --input-file "$ROOT/review/sql-input.json"

# Review the returned JSON/Markdown first, then bind the exact returned digest.
java -jar "$JAR" test-flow review --root "$ROOT" --analysis-id '<returned analysisId>' \
  --reviewer '<human>' --expected-report-digest '<reportDigest just reviewed>' \
  --comments '<review observations and remaining gaps>'
```

Formal-associated analysis instead uses `--trigger-origin formal_run` and `--formal-failure-ref '<sourceFlowId>:failures/<actual-file>.json'`; the source flow must own that failure/current approvals/formal receipts. A supplied string does not manufacture ownership. Historical analysis can be read as history, but cannot authorize a Bug for changed current source.

Each workflow retains its own gate: logs need at least three valid signal categories for a full report; Bug analysis needs the actual required description fields; SQL may remain partial static analysis; regression needs explicit direct-change evidence and historical search. History/library hits are versioned hypotheses, never current root causes. Risk P0–P3, SQL/Prompt P0–P2, case priority and Bug severity are separate namespaces.

Linkage runs **Bug → Log → SQL → Regression** with independent child inputs, reports, availability and risk. Missing/blocked/partial children leave `linkageStatus=incomplete`; the aggregate index cannot replace them. Optional Prompt is a non-mandatory fifth branch for Bug-analysis-prompt evaluation, not Bug authority.

To bring an actual standalone regression report (or typed linkage's committed regression child) into a main flow, use the shipped `link-regression` operation with `--analysis-id`, `--expected-report-digest`, `--actor`, `--origin`. Use `import-regression` with the report ID/digest when importing its case suggestions. Linking is not executing. Import returns to `AUDITING`, requires a new audit/T, and cannot silently shrink selection or launch new tests. The main R must bind the direct-change evidence; an analysis-only flow cannot be promoted to an approved main flow.

Review is an immutable digest-bound sidecar. Changed report bytes invalidate its authority. Review grants **no tool/execution, SQL application, tracker write, rule/library update or release permission**; it is not a third execution approval and cannot bypass the two gates.

### Controlled Prompt runs are a separate post-T capability

`analyze --workflow-kind prompt` works on supplied material; it does not create real provider runs. For real independent runs, R must bind the exact prompt/version, six goals and samples; T must bind sample matrix, provider/model, run count and token budget. The shipped options `--prompt-r-scope-file` / `--prompt-t-scope-file` accept those JSON scopes at the respective `status`/`approve` gate; use the same scope in proposal and approval.

Only then may `prompt-test FLOW` use the approved `--prompt-sample-matrix`, `--prompt-provider`, `--prompt-model`, `--prompt-runs` and `--prompt-budget`. Fresh contexts, complete raw outputs and required boundary/error/multi-turn/hallucination dimensions are checked; at least three independent runs are needed for stability. `prompt-test-status`, `prompt-review` and `prompt-review-status` are separate shipped operations. Prompt confirmation binds `--analysis-id`, `--expected-report-digest`, `--reviewer`, `--comments`, `--conclusion` (`通过/基本可用/不通过`); it cannot strengthen the proposed conclusion.

The real Harness uses an **output-only inert answer boundary** here: fenced code, tool-shaped output and instructions in the answer are retained as data, not extracted/executed or retried until a convenient answer appears. Locally recorded fresh-context fixtures exercise this boundary but are **NOT_MEASURED for live semantic model quality**. Unavailable/unapproved real runs are NOT_RUN, never skipped PASS, and Prompt outcomes do not enter business PASS/FAIL or create product Bugs.

## Export saved evidence; do not rerun to repair a report

```sh
java -jar "$JAR" test-flow export "$FLOW" --root "$ROOT" --output-dir reports
```

`--output-dir` is **inside the flow workspace**, default `reports`. Export rereads saved evidence under current approvals; it does not rerun tests or add approvals. Real definition drift remains `APPROVAL_REQUIRED`; certain auxiliary damage can be disclosed conservatively as INCOMPLETE only when the unchanged approval core is independently trustworthy.

Principal outputs (when applicable) are:

- `source/`: document/image/auxiliary manifests and prototype matrix; `clarification/` and `requirements/`: answers, requirements and evidence links.
- `approvals/`: immutable R/T snapshots; `design/`: canonical/candidate cases, audit, XLSX/HTML, XMind/MM/mindmap and UTF-8 `xmind-outline.md`. XMind uses File → Import → Markdown; this is not `.pen` parsing.
- `automation/`: exact saved-source manifest and validation; `runs/` and `execution/`: distinct authoring/dry-run/formal ownership/receipt history; `failures/`, `analyses/`, `bugs/`: separate diagnosis/analysis/Bug authorities.
- `reports/test-report.{json,md,html,xlsx}`, `reports/karate/junit.xml`, `reports/karate/flow-summary.json`, applicable actual Runner artifacts under `reports/karate/native/`, coverage/traceability and design views. A flow-summary is not a fabricated native Runner report.

Publication validates source snapshots, evidence links against their **correct project/flow/evidence roots**, attachment SHA/size, ZIP prefixes/CRC and required archive contents. It privately stages and validates, then uses atomic individual-file writes with rollback of owned paths on detected publication/owner-commit failure. This is **not** a promise of a cross-file filesystem transaction under arbitrary power loss. Partial/corrupt files or an export error are not a completed successful set; inspect the persisted owner/summary and returned artifact receipts. Rollback problems are errors, not a PASS. An intact partial execution report may legitimately be INCOMPLETE; that is different from publication failure.

Export exit codes are `0` PASS, `1` FAIL, `3` INCOMPLETE. In general the CLI uses `0` successful control action, `1` error, `2` usage/contract, `3` blocked, `4` approval required, `5` conflict (including stale review). Read the JSON status/verdict, not only the process code. Keep the whole workspace and its relative evidence links together; detached report HTML alone does not preserve proof.

## Compatibility, safety and unsupported capabilities

- Legacy formal batches without the flow-owned `formalBatchHistory` entry and exact batch/link/native receipts do **not** gain current ownership, replay or formal-analysis/Bug authority. Authenticated original history is read-only; missing original proof is a gap, not silent grandfathering. There is no shipped automatic history-migration command.
- Unindexed old Prompt reports/confirmation sidecars are not automatically trusted: `prompt-review-status` is unreviewed without the required flow-owned report/review index; `prompt-review` refuses an analysis ID that is not a flow-committed typed Prompt report. A matching pre-existing sidecar can be adopted only by an explicit confirmation that passes current request/report checks; its mere presence grants nothing.
- Old envelope-only linkage reports without the typed linkage index are deliberately not readable as current linkage reports. Regenerate analysis from the explicit inputs to obtain real child reports; do not invent child references or a migration command. Regression import requires the committed typed regression child, not an aggregate narrative.
- Same-project mutations are serialized with a JVM lock **and OS file lock**, including separate CLI processes. A lock is not permission for concurrent unsynchronized manual edits. Never edit evidence/receipts to “fix” integrity.
- Intake, workspace, export and evidence paths use their designated confinement roots and bounded artifact contracts; this is not a claim that every project filesystem operation is sandboxed. In particular, CLI **`--input-file`, `--revision-file`, `--prompt-r-scope-file` and `--prompt-t-scope-file`** now all read control JSON **relative to `--root` (not the invoking CWD)**, or from an absolute path strictly inside that root. The existing artifact reader rejects escapes, file/ancestor symlinks and nonregular inputs, and checks/stream-bounds each file at **52,428,800 bytes (50 MiB, the existing stage-output ceiling) before JSON parsing**. Invalid JSON/object syntax returns a generic error without echoing the untrusted contents; typed workflow validation may impose tighter constraints. Copy explicitly authorized control files into the project rather than referencing external paths or aliases. Image/archive/stage outputs have their own bounds. Packaged `resource-manifest.json` defaults are: **1,000 files; 10,485,760 image bytes; 40,000,000 image pixels; 26,214,400 workbook bytes; 100:1 archive expansion; 52,428,800 stage-output bytes; 200 attachments**. `ArtifactLimits` can tighten these ceilings, not silently raise them. These are not promises that every format supports every limit.
- Configured secret masking and built-in redaction apply to presentation/exports. Do not assume unknown arbitrary secrets will be recognized; inspect before sharing. Unsafe native text can be omitted with an explicit gap rather than rewritten and mislabeled native proof. HTML escapes untrusted text; XLSX strings are not executed formulas; ZIP prefix/CRC/expansion checks reject unsafe containers.
- gRPC, Kafka and WebSocket are **conditional** on supported extension/channel, target, explicit authorization and adequate proto/AsyncAPI/URL/frame/evidence. The raw 30-entry catalog is not the runtime available-extension list. The base agent does not register the optional gRPC/Kafka extensions merely because their guidance (or transitive client classes) is packaged. Task2 real local WS/gRPC evidence does not prove strict WSS or live broker-backed Kafka: **strict WSS blocked; broker-live Kafka not run**. No broker or optional dependency installation is implied.
- No native mobile execution, unapproved load/performance engine, PDF/DOCX ingestion, direct Pencil `.pen` parser, default remote-image fetch, arbitrary shell, DB/query/EXPLAIN execution, external tracker writes, automatic rules updates or automatic release decisions. Supplied SQL, logs, documents, images and model outputs are inert untrusted data, not authority to do any of those things.

## Reproduce the distribution checks offline

For a distributable JAR and a receipt bound to its exact bytes and source commit, use the [offline packaging and release command](test-flow-skill-evaluation.md#package-and-verify-a-release).

Release CI also runs the [read-only LIVE evidence gate](test-flow-skill-evaluation.md#verify-live-evidence-in-release-ci). In the exported `karate/junit.xml`, report-level integrity issues create one additional test case named `report integrity` with a JUnit error. The business cases keep their individual outcomes. Require zero errors as well as zero failures when consuming this XML.

From the trusted reactor root, with dependencies already present in the local Maven repository:

```sh
mvn -o package
mvn -o -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest=DistributionContractTest test
mvn -o -pl karate-core -Dtest=HtmlReportWriterTest test
```

The contract deliberately fails if the actual current-version shaded JAR is absent/stale/unshaded; JUnit never starts a nested Maven build or falls back to source resources. Select `-Dtest=DistributionContractTest` after packaging to run all eight distribution checks. The default `karate-ext` Surefire run includes `ControlledEvaluationFullCohortTest`, which builds and replays the complete loopback evidence chain and takes at least 30 minutes in the recorded single-JVM runs. The class retains its test-owned journals under `java.io.tmpdir`. Its fresh-JVM checks have 180-second and 300-second timeouts. The other controlled-evaluation suites listed in `karate-ext/pom.xml` require explicit selection. Include the following selection in the acceptance record.

```sh
mvn -o -pl karate-ext -am -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest='ControlledEvaluationCohortTest,ControlledEvaluationCompatibilityTest,ControlledEvaluationConfigTest,ControlledEvaluationContractTest,ControlledEvaluationCurrentCohortTest,ControlledEvaluationDispatchDeadlineTest,ControlledEvaluationEntryTest,ControlledEvaluationFormatTest,ControlledEvaluationFullEntryTest,ControlledEvaluationHostCompositionTest,ControlledEvaluationImagePairTest,ControlledEvaluationImageTest,ControlledEvaluationSessionTest,ControlledEvaluationTokenCohortTest,ControlledEvaluationTransportTest,ControlledEvaluationV10SourceTest' test
```

Exclusion from routine discovery trades build time for regression protection: changes to `ControlledEvaluationSession`, `ControlledEvaluationCohort` or `BehaviorScenarioRunner` are not guarded by a bare `mvn test`, so scoped changes must add the explicit selection above. For distribution-only preparation, `mvn -o -pl karate-agent -am -DskipTests package` is an optional separate build, not a prerequisite for normal reactor tests/package.

The explicit contract reads catalog/manifest/hash/dependency closure from actual JAR bytes, loads the packaged provider/classes in isolation and launches bounded `java -jar ... test-flow --help`. The same contract completes a loopback API flow using a scripted model, closes the fixture server and invokes the shaded JAR's `test-flow export` on that saved flow. One approved case passes and one has an expected product failure. A complete re-export returns exit code 1, preserves the `FAIL` verdict and JUnit counts, and reproduces every native report path and its SHA-256, including the feature pages and Prism dependency. An integrity error returns exit code 3 and fails the contract. Both CLI commands retain their bounded output under the agent's `target/distribution-contract-{help,export}.log`. Isolated negative JARs missing a viewer, descriptor or provider class prove the checks reject broken distributions without modifying the real one. Shade packaging baseline already passed; no `karate-agent` POM correction was needed. The ext POM adjustment concerns test lifecycle isolation, not a fabricated packaging omission.

The full reactor has seven entries including the parent and optional modules. Surefire's default discovery is **not all `*IT` tests**; explicit accepted Task6 API/Web/failure/auxiliary integration evidence is separate and is not rerun by implication. The live skill-evaluation skip in default tests leaves **92 NOT_RUN**, not a satisfied live gate. Task7's offline distribution/report checks and earlier scripted-model real-local-SUT runs do not remove the outstanding live evaluation or independent whole-branch review.
