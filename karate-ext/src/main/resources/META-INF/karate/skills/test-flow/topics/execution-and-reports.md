# Execution and reports contract

R and T are independent external approvals bound to exact current definitions/digests. Stage
text, skill selection, can_generate_test_cases, @status tags, lint, review or a Git commit cannot
approve. No stage exposes approve/resume/review or a general shell/network/database/tracker tool.
A stage submits candidates; Java validates disk outputs and real image deliveries before transition.

After T, author only selected cases in the approved target/environment/channel scope. Technical
review and declared dry-run coverage precede formal execution. The real Runner owns native reports,
exit codes and cleanup. Report exact final saved source digests, approved-case identities and the
actual settled runs. mock, model, twin/oracle, authoring checks and dry-run evidence are never
silently promoted to formal SUT evidence. verified-green and validated-product-red are authoring
verification classifications, not business verdicts. Post-run coverage is observed, not declared.

Failures keep classification and actual assertion/evidence. Environment or infrastructure failure
is not automatically a product Bug. Repair may change only authorized scripts, never approved
requirements/cases/assertions or execution permissions. Evidence gaps and failures stay explicit;
no template trace ID, sample root cause, DDL, volume, risk or release verdict is a current fact.

## Implemented external operations

- `TestFlow.review(options)` records digest-bound human review of an auxiliary report;
  it grants no execution, publication, SQL, tracker or rule-library permission.
- `TestFlow.analyze(options)` selects exactly one explicit auxiliary workflow (or linkage);
  it writes analyses/design drafts, not implicit automation or external model/database calls.
  Standalone user-supplied analyses cannot create a formal TestFlow Bug.
- `TestFlow.export(flowId, options)` regenerates delivery from saved validated evidence; it never
  reruns tests or invents approvals/results. Source hashes, confined relative evidence links,
  necessary attachments and ZIP CRC must verify. Partial failure is not a complete success.

CLI equivalents are `karate test-flow review|analyze|export`. `status` is read-only. Analysis review
and formal approvals remain distinct. Prompt fresh-context execution is a separately authorized
main-flow branch; analyze alone never implicitly invokes a model. Offline deterministic CONTRACT
scenarios are not live model-quality evaluation. Unavailable live evaluation stays NOT_RUN.

Canonical cases remain the sole case truth. Grouped sheets, XMind/FreeMind/HTML and UI/API/performance
views reference stable IDs without inflating totals. actual_result/bug_id/owner come from formal
failure/Bug sidecars, not browser localStorage. HTML localStorage is display state only. XLSX cells
are strings; HTML escapes untrusted text and safely embeds JSON. Exports never overwrite input.
