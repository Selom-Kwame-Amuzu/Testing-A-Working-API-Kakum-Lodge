# Postman collection — Kakum Lodge API exploration & sanity checks

Companion collection used to explore the running API and sanity-check the same
endpoints exercised by the REST Assured suite in `api-tests/`. It is **not** the
release gate; CI pass/fail is defined by the Maven test suite.

## Files

| File | Purpose |
| --- | --- |
| `Kakum-Lodge-Bookings.postman_collection.json` | Collection (v2.1) with 7 folders in run order: Cabins, Quotes, Reliable booking, Legacy bookings, Booking history, Framework-level errors, Delete & cleanup |
| `Kakum-Lodge.local.postman_environment.json` | Local environment: `baseUrl = http://localhost:8080` |

## Running

Start the API (in-memory, default port 8080), then either:

- **Postman:** import both files, select the **Kakum Lodge - Local** environment,
  and run the whole collection with the Collection Runner (or send requests one
  by one to inspect responses).
- **Newman (headless sanity check):**

  ```bash
  npx --yes newman@6.2.1 run \
    postman/Kakum-Lodge-Bookings.postman_collection.json \
    -e postman/Kakum-Lodge.local.postman_environment.json
  ```

  Against another host/port, override `baseUrl`:

  ```bash
  npx --yes newman@6.2.1 run \
    postman/Kakum-Lodge-Bookings.postman_collection.json \
    -e postman/Kakum-Lodge.local.postman_environment.json \
    --env-var baseUrl=http://localhost:9090
  ```

  Last local run against the running API: **74 requests, 209 assertions, 0 failed**
  (plus two `pm.sendRequest` side checks).

## What it checks

- **Cabins:** list/get seed cabins, create + update two QA-owned cabins, 404 and
  non-numeric-id 400 error envelopes.
- **Quotes:** seed quotes, the 90-night boundary, missing/reversed/malformed dates,
  non-numeric cabin id, and no booking side effect.
- **Reliable booking:** missing/blank/non-UUID `Idempotency-Key`, create, identical
  replay (same id/Location/body, one booking only), 409 overlap, 409 key reuse with
  a different request, capacity and 90-night validation, unknown cabin.
- **Legacy bookings:** GET/POST/PUT on `/api/bookings`, schema field checks, 400/404
  errors, and the documented limitation that legacy create enforces no overlap or
  idempotency rule.
- **History:** append-only `CREATED -> UPDATED` snapshots with immutable price
  quotes; replay adds no event; history survives hard delete and appends `DELETED`.
- **Framework errors:** unknown route 404, 405 with exact `Allow` header parsing,
  415 unsupported media type, non-numeric query parameters, and the known 406 gap.
- **Delete & cleanup:** 204/404 behaviour, replay after delete returns 409 instead
  of a ghost 201, and all QA cabins/bookings removed. Seed cabins/bookings are only
  read and never modified.

## Variables

Collection-level pre-request script:

- builds a `runId` and a UUID `idempotencyKey` **only when missing**, so resending
  the reliable create request with **Send** reuses the key and demonstrates replay;
- the final `CLEAN-01` request clears per-run variables (`runId`, `idempotencyKey`,
  ids) so the next collection run starts fresh. If you stop a run early, reset
  those collection variables (or use the Collection Runner's fresh variables)
  before running again.

`checkIn` / `checkOut` default to `2031-04-01` / `2031-04-04` and can be changed
for exploratory legacy-booking requests. `baseUrl` comes from the environment or
the collection default (`http://localhost:8080`).

## Known deviation recorded: DEF-01 (406)

`openapi.json` documents `406 Not Acceptable` with the standard `ApiError` JSON
body. Over real HTTP the API currently returns `406` with `Content-Length: 0` and
no `Content-Type`. Request **FW-10** records this current behaviour so the
collection runs green and clearly names the gap; `FrameworkContractTest` keeps the
contract expectation in a `@Disabled` test rather than weakening it. Enable or
remove both once the application maps `HttpMediaTypeNotAcceptableException` through
`GlobalExceptionHandler`.
