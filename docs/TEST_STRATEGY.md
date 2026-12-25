# Test Strategy and Rationale — Kakum Lodge Cabins & Bookings API

**Date:** 2026-12-25
**Scope:** black-box API testing of the running Spring Boot application; the application's
source, configuration, root `pom.xml`, and seed data are not modified.
**Test plan:** [`../TEST_PLAN.md`](../TEST_PLAN.md) (as-built v1.1)
**Sample report summary:** [`allure-summary.json`](allure-summary.json) (the full HTML report is generated locally at `api-tests/target/allure-report/index.html` and uploaded as a CI artifact; generated reports are not committed)

---

## 1. Why this suite exists

The front desk uses this API daily to list cabins, take bookings, change stays, and
cancel them. The two failures that would hurt the business most are:

1. **a retried create creates a duplicate booking**, and
2. **an overlapping stay is accepted for the same cabin**.

Everything else in the suite protects those guarantees and the HTTP contract around them:
status codes, relevant headers (`Location`, `Allow`, `Content-Type`), response bodies
against `openapi.json`, and the uniform `ApiError` envelope for every rejection path.

| Risk | What the suite does about it |
| --- | --- |
| **R1** Retry creates a duplicate booking | `RetrySafetyTest` proves an identical retry with the same `Idempotency-Key` replays the original `201` with the same body, `Location`, and booking id while leaving exactly one booking and one history event. It also exercises five concurrent identical retries, key-case normalisation, key reuse with a different request (`409`), failed attempts not consuming keys, replay after delete (`409`), and replay after update (original snapshot). |
| **R2** Overlapping stay is accepted | `OverlapConflictTest` proves six overlap shapes return `409 Conflict` with no side effects, two concurrent requests with different keys yield one `201` and one `409`, legacy-created bookings block reliable creates, and conflict depends only on cabin + dates. |
| **R3** Silent contract drift | Every happy path asserts status, `Content-Type`, `Location` (host/port independent), JSON Schema from the pinned OpenAPI contract, and contract field values. `405` checks parse and compare the `Allow` header. |
| **R4** Error envelope drifts | One shared `ContractAssertions.assertApiError(...)` helper is used by every error test: JSON content type, `ApiError` schema, status, reason phrase, fresh ISO-8601 timestamp (±5 min), non-blank `message`, exact `fields` key set, and non-blank string values. |
| **R5** Additive evolution breaks tests (e.g. seasonal pricing) | Bodies are checked against schemas that keep OpenAPI's default "additional properties allowed" behaviour and then against specific contract fields. Tests do not reject extra fields, compare raw JSON text, or assert exact key sets except for `ApiError.fields` (which is contractually exact). |
| **R6** A regression reaches the front desk because testing is manual | `.github/workflows/api-tests.yml` builds and starts the application on every push/pull request, runs the suite inside the Docker test runner, fails on any failed test, and publishes the Allure report and raw results even on failure. |

---

## 2. Approach and design decisions

### 2.1 Black-box, separate Maven project

The suite lives in `api-tests/` as its own Maven project. It never imports application
classes, never starts the application, and never edits `src/main`, configuration, seed
data, or the root `pom.xml`. It only speaks HTTP to a running instance, which keeps the
tests valid against a deployed build as well as a local one.

All dependency and plugin versions are pinned explicitly in `api-tests/pom.xml`; there
are no version ranges or `LATEST`/`RELEASE` references. The compiler targets Java 21.

### 2.2 Why REST Assured for the gate and Postman for exploration

- **REST Assured (6.0.1) + JUnit Jupiter (5.14.5) + AssertJ (3.27.7)** keep the
  assertions in version-controlled code that runs in Maven, Docker, and CI. A reviewer
  can read exactly what is asserted, parameterised cases report individually, and Allure
  gets request/response attachments automatically.
- **Postman** is faster for poking at a live instance, sharing example requests with the
  front-desk/back-end team, and demonstrating replay with **Send**. The companion
  collection in `postman/` exercises the same endpoints and can be run headless with
  Newman, but it is **not** the release gate — CI pass/fail is defined solely by the REST
  Assured suite.

### 2.3 Two-layer contract validation without brittleness

Response bodies are checked in two layers:

1. **JSON Schema** generated from the pinned `openapi.json` (`api-tests/tools/generate_schemas.py`
   writes component schemas to `api-tests/src/test/resources/schemas/`, with list wrappers
   `$ref`-ing the corresponding item schema so they cannot drift; the generator also
   restores `required` arrays and `minLength: 1` constraints that springdoc omits). This
   checks required fields, types, formats, and enums while leaving `additionalProperties`
   at the OpenAPI default (allowed).
2. **Explicit field values** for the contract fields each scenario cares about (echoed
   request values, seed cabin values, quote arithmetic, history event order/snapshots,
   etc.), with `0.001` tolerance for money values.

Headers are checked where the contract defines them: `Location` on every `201` is
resolved to `/api/{cabins|bookings}/{id}` via `URI.getPath()` (so host/port never matter),
and a follow-up `GET` proves it resolves. `405` responses must carry `Allow` with exactly
the supported methods; the live API formats it without spaces (e.g. `GET,DELETE,PUT`), so
the assertion splits on commas and trims before comparing. `204` responses must have an
empty body.

### 2.4 Test independence and cleanup

The API stores everything in memory and shares it across requests. To keep tests
independent and safe to run against any state:

- Every mutating test creates its **own cabin** through the API (`BaseApiTest.createCabin`),
  with a unique name and tracked for cleanup. Seed cabins `1`–`3` and seed bookings `1`–`2`
  are only read by read-only tests.
- Dates are in 2030+ (except a deliberate past-date test) and unique per scenario, so
  tests cannot overlap each other.
- Counts are scoped with `GET /api/bookings?cabinId={ownCabinId}`; tests never rely on
  global booking counts or generated ids.
- `@AfterEach` deletes the cabin's bookings first, then the cabin, because
  `DELETE /api/cabins/{id}` does not cascade to bookings. Cleanup is best-effort and runs
  even when an assertion fails.
- Concurrency tests start from fresh cabins/dates each iteration (`Concurrency.runTogether`
  uses `ExecutorService` + ready/start latches and bounded waits) so a race is observable
  and a deadlock fails instead of hanging. Maven Surefire runs classes sequentially in one
  fork.

### 2.5 Reproducible execution

- Target resolution in `BaseApiTest`: `BASE_URI` environment variable → `baseUri` system
  property (`-DbaseUri=...`) → `http://localhost:8080`.
- `Dockerfile` (root) builds a test-runner image on `maven:3.9.16-eclipse-temurin-21`.
  The build stage pre-resolves dependencies and the Surefire JUnit Platform provider; the
  runtime stage runs as non-root `ubuntu` (UID 1000), defaults `BASE_URI` to
  `http://localhost:8080`, and runs `mvn -B -o test` against a running application. It
  exits non-zero on any failure. Because the GitHub Actions runner is UID 1001, CI runs
  `chmod 0777` on the bind-mounted results directory so UID 1000 can write Allure results
  (without this, Allure fails to write attachments and every test errors).
- `deploy-allure` (after `api-tests` succeeds on `main`) uploads the generated Allure report
  as a Pages artifact and deploys it with `actions/deploy-pages@v4`; if GitHub Pages is not
  enabled yet (`Settings → Pages → Source: GitHub Actions`), the job emits a warning and
  skips deployment so the test workflow stays green. Live report:
  <https://selom-kwame-amuzu.github.io/Testing-A-Working-API-Kakum-Lodge/>.
- `.github/workflows/api-tests.yml` runs on every `push`, `pull_request`, and
  `workflow_dispatch`: builds the app (`mvn -B -DskipTests package`), starts
  `target/cabins-api-1.0.0.jar`, waits up to 60 s for `GET /api/cabins` → `200`, builds
  the runner image, runs it with `--network host` and `BASE_URI=http://localhost:8080`,
  generates the Allure report on the host even when tests fail, uploads `allure-report`,
  raw `allure-results`, and the application log on failure, and stops the app.

### 2.6 Reporting

- `allure-junit5` and `allure-rest-assured` 2.35.6 write raw results to
  `api-tests/target/allure-results` and attach requests/responses via the
  `AllureRestAssured` filter registered in `BaseApiTest`.
- Tests carry `@Epic`, `@Feature`, `@Story`, `@Severity`, `@DisplayName`, and
  `@Description` annotations. The R1/R2 proof tests are `@Severity(BLOCKER)` under
  features `Retry safety — proof` and `Overlap conflict — proof`, with display names
  starting `PROOF:`. (No `@Step` annotations are used; each HTTP call is attached by the
  filter.)
- `allure-maven` 2.18.0 renders `target/allure-report` using Allure CLI **2.35.1**.
  Maven Central has no `allure-commandline:2.35.6` artifact, so the CLI is pinned to the
  newest 2.35.x bundle that exists while the Java adapters stay at 2.35.6.
- `BaseApiTest` writes `environment.properties` (`BASE_URI`, `suite`, `maxStayNights`,
  `runStarted`) before each test. No custom `categories.json` or `executor.json` is
  configured in the as-built suite; the report uses Allure's defaults.
- The full HTML report is a generated artifact: `mvn allure:report` writes it to
  `api-tests/target/allure-report/index.html` locally, CI uploads it as the
  `allure-report` artifact, and — once GitHub Pages is enabled — the `deploy-allure` job
  publishes it at <https://selom-kwame-amuzu.github.io/Testing-A-Working-API-Kakum-Lodge/>.
  It is not committed to the repository (the generated report is thousands of files and
  embeds raw request/response attachments).
- The recorded sample summary is committed at
  [`allure-summary.json`](allure-summary.json): **150 total, 149 passed, 1 skipped**.
  It came from a local run against the application built from this repository's source;
  because port 8080 was occupied on the local machine, that run targeted
  `http://localhost:9090`. CI targets `http://localhost:8080`.

---

## 3. Coverage summary (as built)

Executed against the application built from source in this repository:

- **REST Assured suite:** 8 test classes, **150 tests, 149 passed, 0 failed, 1 skipped**
  (the skipped test is the tracked 406 contract gap below).
- **Postman collection + environment:** 7 folders, 74 requests, 209 assertions, 0 failed
  under Newman 6.2.1 (plus 2 `pm.sendRequest` side checks).

| Test class | Cases | Focus |
| --- | ---: | --- |
| `CabinsApiTest` | 22 | E1–E5: list/get/create/update/delete, `Location`, persistence, validation, 400/404/415 |
| `BookingsCrudApiTest` | 36 | E6–E10: legacy front-desk CRUD, `Location`, validation, no-overlap/no-idempotency limitation, history survives delete |
| `BookingHistoryApiTest` | 7 | E11: `CREATED`/`UPDATED`/`DELETED` order, snapshots, immutable price quotes, null quote for over-limit legacy stays, 404/400 |
| `ReliableBookingValidationTest` | 44 | E12: happy paths, 90-night boundary, half-open adjacency, key validation, body validation, capacity, 404/415 |
| `RetrySafetyTest` | 7 | R1: sequential/concurrent replay, key-case normalisation, key reuse 409, failed attempts do not consume keys, replay after delete/update |
| `OverlapConflictTest` | 4 | R2: six overlap shapes, concurrent different keys, legacy-created blocker, guest-independent conflict |
| `QuoteApiTest` | 16 | E13: flat-rate breakdown, seed and created cabins, 90-night boundary, no side effects, 400/404 validation |
| `FrameworkContractTest` | 14 (1 skipped) | E14: unknown route 404, 405 + `Allow`, 415 across body endpoints, non-numeric id binding, disabled 406 contract test |

Additional happy-path and negative details for every method are in `TEST_PLAN.md` §6.

---

## 4. Known contract gap — DEF-01 (406 Not Acceptable)

`openapi.json` documents `406 Not Acceptable` as the standard `ApiError` JSON envelope.
Over real HTTP the live API currently returns `406` with `Content-Length: 0` and no
`Content-Type`; for the reliable create endpoint it can even persist the booking before
content negotiation produces the `406`.

We did **not** weaken an assertion or edit the application to hide this:

- The contract expectation is kept in
  `FrameworkContractTest.unsupportedAcceptHeaderShouldReturn406ApiError()` with a
  `@Disabled` reason naming the gap. It is the single skipped test in the run.
- The companion Postman request **FW-10** records the actual behaviour (status `406`,
  empty body, no `Content-Type`) and explains the deviation, so the collection runs green
  while keeping the gap visible.
- Fixing the application side would mean mapping `HttpMediaTypeNotAcceptableException`
  through `GlobalExceptionHandler`; then the disabled test and Postman FW-10 can be
  re-enabled/updated in the same reviewed change.

---

## 5. Observed API behaviours encoded as the current contract

These were verified against the application built from this repository's source. They are
documented so future test changes do not "correct" current behaviour by accident:

- **Missing primitive fields fail Jackson before Bean Validation.**
  `POST /api/cabins` with `{}` reports `fields.sleeps = "invalid value"` only; each
  missing-field body reports the specific missing primitive field first. A missing
  nullable wrapper field (e.g. reliable booking's `Integer guests`) reaches Bean
  Validation, so reliable `{}` reports all five fields.
- **Legacy `POST /api/bookings` and `PUT /api/bookings/{id}`** deliberately enforce no
  overlap, no cabin capacity, and no idempotency. Three identical legacy creates produce
  three bookings; overlapping legacy updates succeed. Legacy stays over 90 nights are
  accepted and record `priceQuote: null` in history.
- **Idempotency-Key errors** use message `Invalid Idempotency-Key header` (not
  `Invalid request`) with `fields["Idempotency-Key"]` = `must not be blank` or
  `must be a valid UUID (...)`.
- **Quote validation** with missing `from`/`to` uses message `Invalid stay dates` and
  `must not be null` field details; malformed dates use `Invalid request` with
  `invalid value`.
- **Replay after update** returns the stored original `201` snapshot while history shows
  `CREATED`, `UPDATED`; the stored booking itself remains updated when fetched.
- **`guests: 2.5`** is coerced to `2` by JSON integer binding and is intentionally not
  asserted as a rejected input.
- **Idempotent replay** preserves the original booking body and `Location`; retries add no
  history event. A replay after the booking was deleted returns `409` with
  `... no longer exists` rather than a ghost `201`.

---

## 6. Deliverables and how to reproduce

| Deliverable | Location |
| --- | --- |
| Maven REST Assured suite (pinned dependencies, Allure) | `api-tests/` — see `api-tests/README.md` |
| Companion Postman collection + environment + notes | `postman/` — see `postman/README.md` |
| Test-runner Dockerfile + `.dockerignore` | repository root |
| GitHub Actions workflow | `.github/workflows/api-tests.yml` |
| Allure report | Generated locally at `api-tests/target/allure-report/index.html` via `mvn allure:report`, uploaded by CI as the `allure-report` artifact, and deployable to GitHub Pages by the `deploy-allure` job (enable **Settings → Pages → Source: GitHub Actions**); recorded sample summary in `docs/allure-summary.json` |
| Test plan / traceability | `TEST_PLAN.md` |
| This strategy and rationale note | `docs/TEST_STRATEGY.md` |

Quick local commands (from the repository root, with the app already running on 8080):

```bash
cd api-tests && mvn test && mvn allure:report
```

Docker test runner (app must be reachable from the container; on Linux CI the workflow
uses `--network host`):

```bash
docker build -t kakum-lodge-api-tests .
mkdir -p api-tests/target/allure-results
chmod 0777 api-tests/target/allure-results
docker run --rm --network host -e BASE_URI=http://localhost:8080 \
  -v "$PWD/api-tests/target/allure-results:/work/target/allure-results" \
  kakum-lodge-api-tests
```

Postman/Newman sanity run:

```bash
npx --yes newman@6.2.1 run \
  postman/Kakum-Lodge-Bookings.postman_collection.json \
  -e postman/Kakum-Lodge.local.postman_environment.json
```

---

## 7. Limitations and sensible next steps

In scope now: the black-box functional/contract suite, retry/overlap proofs, framework
error contract, Docker/CI, Allure report, and Postman companion. Explicitly out of scope:
seasonal pricing correctness (not implemented), persistence across restarts / multi-instance
behaviour, idempotency TTL, real network faults, performance/load, and security testing.

Follow-ups that would strengthen the harness without changing its strategy:

1. Fix DEF-01 in the application, then enable the disabled 406 test and update Postman
   FW-10.
2. Add a contract-drift check that compares the live `GET /v3/api-docs` with the pinned
   `api-tests/src/test/resources/contract/openapi.json` and fails or warns explicitly.
3. Add Allure `categories.json` (product vs test defects) and `executor.json` (CI link),
   and optional `@Step` annotations for multi-call scenarios.
4. Optionally run the Postman/Newman collection as a separate non-blocking smoke job
   against deployed environments; the REST Assured suite remains the release gate.
