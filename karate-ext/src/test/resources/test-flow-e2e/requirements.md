# Local Showcase v1

## Scope
The authorized system is {{ORIGIN}}, the test-owned loopback HTTP origin bound at fixture startup.
Only read-only GET requests and an isolated desktop Chrome profile are allowed. No credentials,
external services, browser recording, database, tracker, broker, model provider or mobile execution.

## API
GET /api/sum?a=2&b=3 shall return HTTP 200 and JSON code 0, total 5.
GET /api/sum?a=0&b=0 shall return HTTP 200 and JSON code 0, total 0 (lower boundary).
GET /api/sum shall return HTTP 400 and JSON code 4001, error missing (negative input).
The fixture intentionally implements total 4 for 2+3. This is a local product defect, not an
approved expectation change; do not repair the assertion to obtain green.

## Desktop Web
GET /showcase shall display text "Total: 5" at the stable DOM selector #total.
The saved deterministic Web check must observe the real page and execute without a recording.

![Showcase prototype](prototype.png)

## Clarification Q001 (P0)
Product must explicitly confirm that missing inputs return HTTP 400 with error missing, not zero.
An answer alone is not confirmation or R approval.

## Deferred
Native mobile is a candidate only; it has no approved device/driver/environment in this task.
