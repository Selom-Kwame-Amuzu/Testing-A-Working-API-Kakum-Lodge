# API Test Plan — Kakum Lodge Cabins & Bookings API

**Version:** 1.1 (as-built; reconciled with the implemented suite)
**Date:** 2026-12-25
**Author:** QA Engineer (API Testing Fundamentals lab)
**System under test:** Kakum Lodge Cabins API (`com.kakum.lodge`, Spring Boot 4.1, JDK 21, in-memory repositories)
**Contract source of truth:** `openapi.json` (OpenAPI 3.1.0, also served live at `GET /v3/api-docs`) and `API_DESIGN.md`
**Companion documents:** `README.md` (how to run the app), `API_DESIGN.md` (retry contract), `DESIGN_RATIONALE.md`, `TEST_NOTE.md` (what the application's own unit tests cover), `api-tests/README.md` (suite usage), `postman/README.md` (exploration collection), `docs/TEST_STRATEGY.md` (strategy and rationale note)

> This plan covers **black-box API testing only**. The application source code, its configuration, root `pom.xml`, and seed data are **not modified**. All work lives in a separate Maven test project (`api-tests/`), a companion Postman collection (`postman/`), a test-runner `Dockerfile`, a GitHub Actions workflow (`.github/workflows/api-tests.yml`), and documentation under `docs/`.

---

## 1. Objective and risk focus

The front desk depends on this API daily. The manager needs an automated suite that runs on every change, before release, and fails loudly when any of these regressions occurs:

| # | Business risk | How the suite catches it |
|---|---|---|
| R1 | **A retried create request creates a duplicate booking** (double-booking incident) | `RetrySafetyTest` — an identical request + same `Idempotency-Key` replays the original `201` with the same `id`, `Location`, and body while leaving exactly one booking and one history event; five concurrent identical requests also produce one booking across five iterations; key case normalisation, key reuse (`409`), failed attempts not consuming keys, replay after delete (`409`), and replay after update (original snapshot) are also covered |
| R2 | **An overlapping stay is accepted for the same cabin** | `OverlapConflictTest` — six overlap shapes return `409 Conflict` with the `ApiError` shape and no booking stored; concurrent different keys produce one `201` and one `409`; legacy-created bookings block reliable creates; conflict depends only on cabin and dates |
| R3 | **An existing endpoint changes its contract silently** (status codes, headers, payload shape, validation) | Contract assertions on status, relevant headers (`Location`, `Allow`, `Content-Type`), and body validated against the OpenAPI schemas for every endpoint in scope |
| R4 | **Error responses lose the standard `ApiError` shape** | Every negative case goes through `ContractAssertions.assertApiError(...)`: `{timestamp, status, error, message, fields}`, fresh ISO-8601 timestamp (±5 min), exact `fields` key set, including framework errors (`400`, `404`, `405`, `409`, `415`); the expected `406` envelope is kept in a disabled contract test (DEF-01) |
| R5 | **A framework upgrade or refactor breaks additive evolution** (e.g. seasonal pricing adds response fields) | Bodies are validated as JSON Schema against schemas generated from `openapi.json` (additional properties allowed) and then field-by-field on contract fields; tests never compare raw JSON text, never require "no other fields", and never assert exact response key counts |
| R6 | **A regression reaches the front desk because testing was manual** | GitHub Actions runs the suite in Docker on every push and pull request, fails the job on any failed test, and publishes the Allure report and raw results even on failure |

---

## 2. Scope

### 2.1 In scope — endpoints under test

All endpoints are reached against a running application at `BASE_URI` (default `http://localhost:8080`).

| # | Method | Path | Purpose | Success | Error statuses in contract |
|---|---|---|---|---|---|
| E1 | GET | `/api/cabins` | List cabins, ordered by id | `200` array of `CabinResponse` | `405`, `406` |
| E2 | GET | `/api/cabins/{id}` | Fetch one cabin | `200` `CabinResponse` | `400`, `404`, `405`, `406` |
| E3 | POST | `/api/cabins` | Create a cabin | `201` + `Location` + `CabinResponse` | `400`, `405`, `406`, `415` |
| E4 | PUT | `/api/cabins/{id}` | Replace a cabin | `200` `CabinResponse` | `400`, `404`, `405`, `406`, `415` |
| E5 | DELETE | `/api/cabins/{id}` | Delete a cabin | `204` no body | `400`, `404`, `405`, `406` |
| E6 | GET | `/api/bookings` | List bookings; optional `?cabinId=` filter | `200` array of `BookingResponse` | `400`, `405`, `406` |
| E7 | GET | `/api/bookings/{id}` | Fetch one booking | `200` `BookingResponse` | `400`, `404`, `405`, `406` |
| E8 | POST | `/api/bookings` | Legacy front-desk create (no overlap, capacity, or idempotency rules) | `201` + `Location` + `BookingResponse` | `400`, `404`, `405`, `406`, `415` |
| E9 | PUT | `/api/bookings/{id}` | Legacy front-desk replace (no overlap or capacity rules) | `200` `BookingResponse` | `400`, `404`, `405`, `406`, `415` |
| E10 | DELETE | `/api/bookings/{id}` | Legacy front-desk hard delete | `204` no body | `400`, `404`, `405`, `406` |
| E11 | GET | `/api/bookings/{id}/history` | Append-only audit history, survives delete | `200` array of `BookingHistoryResponse` | `400`, `404`, `405`, `406` |
| E12 | POST | `/api/cabins/{cabinId}/bookings` | **Retry-safe create** (requires `Idempotency-Key` UUID header) | `201` + `Location` + `BookingResponse` (original or replay) | `400`, `404`, `405`, `406`, `409`, `415` |
| E13 | GET | `/api/cabins/{cabinId}/quote?from=&to=` | Price a stay without creating a booking | `200` `PriceQuoteResponse` | `400`, `404`, `405`, `406` |
| E14 | any | unknown route (e.g. `/api/does-not-exist`) and wrong methods on known routes | Framework error envelope checks | — | `404`, `405`, `406`, `415` |

### 2.2 Explicitly out of scope (and why)

- **Seasonal pricing correctness** — not implemented yet; only the pricing seam exists. The suite protects the current flat-rate contract (`nightlyRate × nights`) and tolerates additive fields (see §5.4). When seasonal pricing ships, only pricing-value assertions should need updating.
- **Persistence across restarts / multi-instance behaviour** — storage is in memory by design; idempotency records and history do not survive a restart.
- **Idempotency-key expiry/TTL** — not implemented; keys live for the process lifetime.
- **Real network failure modes** (timeouts, dropped responses, proxies, client retry loops) — retry is simulated by repeating HTTP requests; concurrency is exercised with parallel threads against the running server.
- **Performance, load, soak, and security testing** (authn/authz, rate limiting, TLS) — not part of this API contract.
- **Modifying or "fixing" the application** — a failing test is a finding to report, never a reason to edit `src/main`, root `pom.xml`, configuration, or seed data of the application.
- **Overlap/idempotency/capacity on the legacy endpoints** — `POST /api/bookings` and `PUT /api/bookings/{id}` intentionally do not enforce these rules. Tests document the current contract and must **not** expect `409` from E8/E9.

### 2.3 Assumptions and dependencies

- JDK 21 and Maven are available (locally, and inside the container image).
- The application is started separately (locally by the developer, in CI by the workflow) on a clean in-memory state. No test starts or stops the application or imports application classes.
- Default configuration: `server.port=8080`, `booking.max-stay-nights=90`.
- Seed data present at startup:
  - Cabins: `1` Canopy (sleeps 2, rate 650.00), `2` Riverside (sleeps 4, rate 900.00), `3` Forest Family (sleeps 6, rate 1200.00).
  - Bookings: `1` cabin 2, 2026-12-20 → 2026-12-23, 3 guests, `Test Guest One`, `0000000001`; `2` cabin 1, 2026-12-27 → 2026-12-29, 2 guests, `Test Guest Two`, `0000000002`.
- Timestamps, generated ids, and `Location` host/port are **not** hard-coded; assertions are relational (see §5.4).

---

## 3. Tools

| Layer | Tool (version pinned in `api-tests/pom.xml`) | Use |
|---|---|---|
| API test framework | **REST Assured 6.0.1** + `json-schema-validator` 6.0.1 | HTTP requests, header/body/status assertions, JSON Schema validation, request/response logging |
| Test runner | **JUnit Jupiter 5.14.5** + `junit-platform-launcher` 1.14.5 | Test lifecycle, parameterized tests (`@ParameterizedTest`/`@MethodSource`), independence per test method |
| Assertions | **AssertJ 3.27.7** | Readable `given/when/then` assertions on extracted values with descriptive failure messages |
| Contract validation | JSON Schema files generated from the pinned `openapi.json` by `api-tests/tools/generate_schemas.py` into `api-tests/src/test/resources/schemas/` (12 schemas: 9 component schemas plus 3 list wrappers `$ref`-ing their item schema; generator restores `required`/`minLength` constraints omitted by springdoc); pinned contract at `api-tests/src/test/resources/contract/openapi.json` | Validate bodies against `CabinResponse`, `BookingResponse`, `PriceQuoteResponse`, `BookingHistoryResponse`, `NightlyRateResponse`, `ApiError` and their list wrappers |
| Test data / JSON | Plain Java JSON builders in `support/TestData.java` (no Jackson `ObjectMapper` on the test classpath) | Build canonical request payloads as JSON strings; `null` values omit fields |
| Reporting | **Allure 2.35.6** (`allure-junit5`, `allure-rest-assured`) + `allure-maven` 2.18.0 | Per-test pass/fail, severity, feature/story grouping, request/response attachments; HTML report generated with Allure CLI **2.35.1** |
| Build | **Maven 3.9.x**, `maven-surefire-plugin` 3.5.6 (single fork), `maven-compiler-plugin` 3.15.0 (release 21); no failsafe plugin | Standard `src/test/java` layout; `mvn test` runs the suite |
| Exploration | **Postman** collection (v2.1) + local environment in `postman/`; optional Newman 6.2.1 run | Manual exploration and sanity checks of the same endpoints; **not** the pipeline gate |
| Containerisation | **Docker** multi-stage `maven:3.9.16-eclipse-temurin-21` test-runner image (runs as `ubuntu` UID 1000, offline `mvn -B -o test`) | Runs the suite in CI against `BASE_URI`; does not bundle the application |
| CI/CD | **GitHub Actions** (`.github/workflows/api-tests.yml`) | Runs on every push/PR/workflow_dispatch, fails on test failure, uploads Allure report/results and failure logs |
| Source control | Git / GitHub | Conventional Commits, incremental history |

**Why REST Assured for the pipeline and Postman for exploration:** REST Assured keeps the assertions in version-controlled code, integrates with JUnit/Allure/Maven/Docker, and lets a reviewer see exactly what is asserted. Postman is faster for poking at a live instance and sharing a request collection with the front-desk/back-end team, but it is not the release gate.

---

## 4. Test environment and data strategy

### 4.1 Environment

| Item | Value |
|---|---|
| Base URI | `BASE_URI` environment variable → `baseUri` system property (`-DbaseUri=...`) → default `http://localhost:8080` (resolved in `BaseApiTest` and assigned to REST Assured `baseURI`) |
| Application under test | Started independently; CI builds `mvn -B -DskipTests package`, starts `target/cabins-api-1.0.0.jar`, and waits up to 60 s for `GET /api/cabins` to return `200` before running tests |
| Contract file | Pinned copy at `api-tests/src/test/resources/contract/openapi.json`; JSON Schemas (12 files: component schemas plus `$ref` list wrappers) generated offline from it into `api-tests/src/test/resources/schemas/` by `api-tests/tools/generate_schemas.py` and checked in. No live `/v3/api-docs` drift diff is implemented (see §11 follow-ups) |
| Local run | `cd api-tests && mvn test` with the app running on the target port; tests are self-isolating (below). The recorded sample Allure summary (`docs/allure-summary.json`) came from a local run on port 9090 because port 8080 was occupied by another instance; CI runs on 8080. Full HTML reports are generated locally with `mvn allure:report` and uploaded by CI; they are not committed |
| CI run | Fresh application process on `localhost:8080`; suite runs inside the Docker test runner with `--network host`; results are bind-mounted to `api-tests/target/allure-results` |

### 4.2 Test data rules (independence)

Because storage is in-memory and shared, **every test creates what it needs and scopes assertions to its own data**:

1. **Dedicated cabin per mutating test.** `BaseApiTest.createCabin(...)` calls `POST /api/cabins`, asserts `201`, tracks the id in `createdCabins`, and returns it. Cabin tests and booking tests never write to seed cabins 1–3. Read-only tests assert seed cabins/bookings.
2. **Unique future dates per scenario.** Dates are in 2030+ (except the deliberate past-date case `2020-01-01 → 2020-01-03` in `RBOOK-CREATE-06`), allocated per scenario so no two tests overlap.
3. **Scoped counts.** "Exactly one booking exists" is asserted with `GET /api/bookings?cabinId={ownCabinId}` (`BaseApiTest.bookingIdsForCabin`), never by comparing the global booking list length. Global counts are only used as before/after equality checks for rejected creates.
4. **No global counters.** IDs are captured from responses (or the `Location` header/path), never assumed.
5. **Cleanup.** `@AfterEach cleanUpCreatedCabins()` walks tracked cabins in reverse creation order, lists each cabin's bookings with `GET /api/bookings?cabinId={id}`, deletes each booking with `DELETE /api/bookings/{id}`, then deletes the cabin with `DELETE /api/cabins/{id}`. Cleanup is best-effort (exceptions ignored) and runs even when an assertion fails. Tests that delete resources themselves make repeat deletes harmless.
6. **No ordering dependency.** Each test passes individually and in any order because every mutating test uses its own cabin and date window; a "no change" assertion captures the count before the action.
7. **Known API quirk to respect:** `DELETE /api/cabins/{id}` does not delete the cabin's bookings. Cleanup deletes bookings first; tests do not assume cascading.
8. **Fixed fixture values.** Canonical reliable-create payload from `TestData`:
   ```json
   {"checkIn":"2031-03-10","checkOut":"2031-03-13","guests":2,"guestName":"Ama Mensah","phone":"0244000111"}
   ```
   for a cabin with `sleeps >= 2`. `TestData.newKey()` generates a fresh UUIDv4 `Idempotency-Key` per test; keys are captured in variables when a retry must reuse them. Default fixture cabin from `createCabin()` is sleeps 3, nightly rate 700.00, with a unique name.

### 4.3 Postman collection and environment

- Files: `postman/Kakum-Lodge-Bookings.postman_collection.json` (collection schema v2.1.0) and `postman/Kakum-Lodge.local.postman_environment.json` (environment with `baseUrl = http://localhost:8080`); notes in `postman/README.md`.
- 7 folders in run order, **74 requests**, **209 assertions** (plus two `pm.sendRequest` side checks):
  1. `1. Cabins (CRUD + validation)` — 11 requests (`CAB-01`…`CAB-11`)
  2. `2. Quotes (read-only pricing)` — 11 requests (`QUO-01`…`QUO-11`)
  3. `3. Reliable booking (retry-safe POST)` — 12 requests (`REL-01`…`REL-12`)
  4. `4. Legacy bookings (front-desk CRUD)` — 14 requests (`BKG-01`…`BKG-14`)
  5. `5. Booking history` — 4 requests (`HIS-01`…`HIS-04`)
  6. `6. Framework-level errors` — 10 requests (`FW-01`…`FW-10`)
  7. `7. Delete & cleanup` — 12 requests (`DEL-01`…`DEL-11`, `CLEAN-01`)
- Collection variables (13): `baseUrl`, `checkIn` (`2031-04-01`), `checkOut` (`2031-04-04`), `runId`, `cabinId`, `reliableCabinId`, `bookingId`, `duplicateBookingId`, `reliableBookingId`, `reliableLocation`, `reliableCreateBody`, `legacyBookingLocation`, `idempotencyKey`.
- A collection-level pre-request script generates `runId` and a UUID `idempotencyKey` only when they are empty, so resending the reliable create request with **Send** reuses the key and demonstrates replay. The final request `CLEAN-01` sanity-checks seed cabins, verifies no QA cabins remain, and unsets per-run variables (`cabinId`, `reliableCabinId`, `bookingId`, `duplicateBookingId`, `reliableBookingId`, `reliableLocation`, `reliableCreateBody`, `legacyBookingLocation`, `idempotencyKey`, `runId`).
- `FW-10` records the actual behaviour of the known 406 gap (status `406`, empty body, no `Content-Type`) so the collection stays green while naming the deviation (`DEF-01`, §8/`docs/TEST_STRATEGY.md`); the REST Assured contract test remains `@Disabled` rather than weakened.
- Verified locally with Newman 6.2.1: 74 request items / 76 HTTP requests including 2 `pm.sendRequest` side checks, 209 assertions, 0 failed. Postman/Newman is not the CI gate.

---

## 5. Test suite design (Maven project)

### 5.1 Project layout

The test suite is its own Maven project under `api-tests/`; the application's `pom.xml` and `src/main` are untouched. Supporting deliverables live at the repository root.

```
APIT/                                  # repository root (application baseline unchanged)
├── Dockerfile                         # multi-stage test-runner image (does not bundle the app)
├── .dockerignore
├── TEST_PLAN.md                       # this plan (v1.1 as-built)
├── api-tests/                         # separate Maven test project
│   ├── pom.xml                        # all dependency/plugin versions pinned via <properties>
│   ├── README.md                      # local, Docker, CI run instructions
│   ├── tools/generate_schemas.py      # offline schema generator from openapi.json
│   └── src/test/
│       ├── java/com/kakum/lodge/api/
│       │   ├── support/BaseApiTest.java        # base URI resolution, Allure filter, env file, fixtures, cleanup
│       │   ├── support/TestData.java           # JSON string builders, fresh UUID keys, canonical values
│       │   ├── support/ContractAssertions.java # ApiError, Location, schema, cabin/booking/quote/history helpers
│       │   ├── support/Concurrency.java        # start-latch concurrent runner with bounded waits
│       │   ├── CabinsApiTest.java              # E1–E5
│       │   ├── BookingsCrudApiTest.java        # E6–E10
│       │   ├── BookingHistoryApiTest.java      # E11
│       │   ├── ReliableBookingValidationTest.java # E12 happy paths and validation
│       │   ├── RetrySafetyTest.java            # E12 retry/idempotency (R1)
│       │   ├── OverlapConflictTest.java        # E12 overlap (R2)
│       │   ├── QuoteApiTest.java               # E13
│       │   └── FrameworkContractTest.java      # E14 404/405/415/400 + disabled 406 contract test
│       └── resources/
│           ├── contract/openapi.json           # pinned OpenAPI snapshot
│           └── schemas/*.schema.json           # 12 generated standalone schemas (checked in)
├── postman/
│   ├── Kakum-Lodge-Bookings.postman_collection.json
│   ├── Kakum-Lodge.local.postman_environment.json
│   └── README.md
├── docs/
│   ├── TEST_STRATEGY.md
│   └── allure-summary.json                    # recorded sample report statistics (full HTML is generated / CI artifact)
└── .github/workflows/api-tests.yml
```

- **Schemas checked in:** `ApiError`, `BookingHistoryResponse`, `BookingHistoryResponseList`, `BookingRequest`, `BookingResponse`, `BookingResponseList`, `CabinRequest`, `CabinResponse`, `CabinResponseList`, `CreateBookingRequest`, `NightlyRateResponse`, `PriceQuoteResponse` (each as `<Name>.schema.json`). The generator copies the root `openapi.json` to `contract/openapi.json` and writes component schemas with local component `$ref`s inlined, list wrappers that `$ref` their item schema, restored `required` arrays for response/error contracts, and `minLength: 1` for `@NotBlank` request fields; `additionalProperties` is left at the OpenAPI default (allowed), never `false`.
- **No extra configuration files:** there are no `fixtures/*.json`, no `allure/categories.json`, no `junit-platform.properties`, and no `logback-test.xml`. Report environment metadata is written at run time by `BaseApiTest` to `target/allure-results/environment.properties`; logging uses `slf4j-simple` with its level set in the Surefire plugin configuration.
- **Dependency management rules:** every dependency and plugin version is declared explicitly (REST Assured/JSON Schema `6.0.1`, JUnit Jupiter `5.14.5`, JUnit Platform Launcher `1.14.5`, AssertJ `3.27.7`, Allure `2.35.6`, slf4j-simple `2.0.17`; compiler `3.15.0`, Surefire `3.5.6`, resources `3.4.0`, clean `3.4.1`, jar `3.4.2`, install `3.2.0`, deploy `3.2.0`, allure-maven `2.18.0`); no version ranges, no `LATEST`/`RELEASE`; compiler release 21. `allure-maven` uses `<reportVersion>2.35.1</reportVersion>` because Maven Central has no `allure-commandline:2.35.6` artifact; the Java adapters remain `2.35.6`.

### 5.2 Test style — given / when / then

Every test is written as labelled `given` / `when` / `then` comments with a business-readable `@DisplayName`, e.g.:

```java
@Test
@Story("Identical retry with the same Idempotency-Key")
@Severity(SeverityLevel.BLOCKER)
@DisplayName("PROOF: repeating an identical create with the same Idempotency-Key replays 201 and never creates a duplicate")
void repeatedCreateWithSameIdempotencyKeyReplaysOriginalAndCreatesNoDuplicate() {
    // given: an empty cabin, a fresh key, and the canonical create payload
    // when (step 1..3): the first create and two byte-identical retries
    // then: all 201 with the same id/Location/body, one booking, one CREATED history event
}
```

Allure annotations used: `@Epic("Kakum Lodge API")`; `@Feature` per area (`Cabins`, `Bookings (front-desk CRUD)`, `Retry-safe booking: happy path and validation`, `Retry safety — proof`, `Overlap conflict — proof`, `Booking history`, `Price quotes`, `Framework-level HTTP contract`); `@Story` per scenario group; `@Severity` (`BLOCKER` for the R1/R2 proof tests and daily happy paths; `CRITICAL`/`NORMAL` otherwise); `@DisplayName` on every test; `@Description` on selected scenario tests. The `AllureRestAssured` filter registered in `BaseApiTest` attaches request/response details, and `RestAssured.enableLoggingOfRequestAndResponseIfValidationFails()` logs failing exchanges. No `@Step` annotations are used; each HTTP call is attached individually by the filter.

### 5.3 Concurrency tests

- `support/Concurrency.runTogether(List<Supplier<Response>>)` executes each call on a fixed thread pool sized to the task count. A `ready` `CountDownLatch` makes all tasks signal readiness; each task waits up to 10 s on a `start` latch; the test waits up to 10 s for all tasks to be ready, releases the start latch, then collects responses in submission order with `Future.get(15, TimeUnit.SECONDS)`. The pool is shut down with `shutdownNow()` in `finally`, so a deadlock fails the test with a timeout instead of hanging CI, and statuses are returned in task order.
- `RBOOK-RETRY-02` (`RetrySafetyTest`) fires 5 identical POSTs with the same key concurrently, repeated for 5 iterations with a fresh cabin and fresh key each iteration.
- `RBOOK-CONFLICT-02` (`OverlapConflictTest`) fires 2 concurrent overlapping POSTs under different keys, repeated for 5 iterations with a fresh cabin and fresh keys each iteration.
- There is **no** `@Tag("concurrency")` and no Maven parallel configuration; concurrency tests run as part of the normal suite in a single Surefire fork (`forkCount=1`, `reuseForks=true`).

### 5.4 Contract validation approach (how "full response body" is checked without brittleness)

For **every** response:

1. **Status code** equals the scenario's expected code.
2. **Content-Type** is checked by `assertJsonResponse`: non-null and starting with `application/json` for every JSON body (including errors); `204` responses are checked by `assertNoContent` for status `204` and an empty body string.
3. **Relevant headers:**
   - `Location` on every `201` (`POST /api/cabins`, `POST /api/bookings`, `POST /api/cabins/{cabinId}/bookings`) is checked by `assertLocation(response, collection, id)`: non-blank, parsed with `URI.create(...)`, and its `getPath()` must equal `/api/{collection}/{id}` where `{id}` is the body's `id`. The host/port is not checked, so local/Docker/CI addresses all work. Follow-up `GET` requests on the path prove it resolves for happy paths. `RBOOK-RETRY-01` additionally asserts the replay `Location` **header value** equals the first response's header.
   - `Allow` on `405`: the header must be non-blank; the assertion splits on commas, trims whitespace, drops empty tokens, and compares the method set with `containsExactlyInAnyOrder` against the supported methods for that path. The live API formats `Allow` without spaces (e.g. `GET,DELETE,PUT`), which the split/trim handles.
   - `Idempotency-Key` replay preserves the original `Location` value/path and body (including `id`); see `RBOOK-RETRY-01`.
4. **Body schema validation** against the matching generated schema on the test classpath (`schemas/<Name>.schema.json`):
   - `CabinResponse`, `BookingResponse`, `PriceQuoteResponse`, `BookingHistoryResponse`, `NightlyRateResponse`, `ApiError`; list endpoints and history use `CabinResponseList`, `BookingResponseList`, `BookingHistoryResponseList`, which validate each element against the item schema (arrays validated element-by-element).
   - Schema validation is **structural**: required properties, types, formats (`int64`, `int32`, `date`, `date-time`, `uuid` pattern), enums (`CREATED|UPDATED|DELETED`). `additionalProperties` stays at the OpenAPI default (allowed) — a new field such as a seasonal price breakdown must **not** fail these tests.
5. **Field-level value assertions** on every contract field the scenario cares about (not just "not null"): `assertCabinBody` checks JSON content type, schema, `id`, `name`, `sleeps`, and `nightlyRate` (`isCloseTo(..., within(0.001))`); `assertBookingBody` checks JSON content type, schema, `id`, `cabinId`, `checkIn`, `checkOut`, `guests`, `guestName`, `phone`; `assertQuoteBody` checks status `200`, JSON content type, `PriceQuoteResponse` schema, `cabinId`, `from`, `to`, `nights` (computed from ISO dates), `total` (`nightlyRate × nights`, tolerance `0.001`), `nightlyRates` size equal to `nights`, each `date` consecutive from `from`, and each `rate` equal to the cabin rate (tolerance `0.001`); `assertHistory` checks status `200`, JSON content type, `BookingHistoryResponseList` schema, exact event count and order, strictly increasing `eventId`, matching `bookingId`, expected `type`, parseable `occurredAt`, and non-null `booking` snapshot.
6. **`ApiError` shape assertions** (every error path, including framework errors) via `ContractAssertions.assertApiError(response, expectedStatus, expectedFieldKeys...)`:
   - `timestamp` is parsed with `Instant.parse` and must be within **5 minutes** of `Instant.now()` (not a hard-coded/fixed value).
   - `status` is an integer equal to the HTTP status.
   - `error` equals the HTTP reason phrase (`Bad Request`, `Not Found`, `Method Not Allowed`, `Not Acceptable`, `Conflict`, `Unsupported Media Type`, `Internal Server Error`).
   - `message` is a non-blank string. Where the contract names a message or meaningful keyword, tests assert a **case-insensitive substring** using `assertMessageContains` / `assertFieldContains` (e.g. unknown cabin contains the cabin id and `not found`; overlap message contains the cabin and `already booked`; key reuse contains `idempotency-key` and `different request`); some stable messages are asserted with exact equality (e.g. `Invalid request`, `Invalid Idempotency-Key header`, `Check-out must be after check-in`, `Stay exceeds the maximum length`, `Guests exceed cabin capacity`, the overlap message, `Resource not found`, `Method not allowed`, `Unsupported media type`).
   - `fields` is a JSON object whose key set is asserted **exactly** with `containsExactlyInAnyOrder(expectedFieldKeys)` (empty for `404`/`405`/`409`/`415`, specific keys for validation errors). Every value must be an instance of `String` and non-blank.
7. **Exact-value assertions** are used for deterministic domain values (seed cabin fields, echoed request fields, quote totals, date/nights arithmetic, enum values, history snapshots). They are **not** used on timestamps, generated ids, or the set of keys present in a success response object. Replay tests compare the replay body map to the previously captured original body map for equality.
8. **Optional known fields** (e.g. `BookingHistoryResponse.priceQuote` may be `null` per contract) are asserted for presence and nullability per scenario; `HIST-05` checks the key is present with a `null` value.

### 5.5 Parallelism and isolation

Maven Surefire runs in a single fork (`forkCount=1`, `reuseForks=true`) and test classes/methods run sequentially by default (no `junit-platform.properties` and no JUnit parallel configuration) because booking overlap and idempotency are stateful across the shared in-memory API. Within a class, each test uses its own cabin and date window, so failures are isolated. CI starts a fresh app process per run, so repeated runs are deterministic; locally, the data rules in §4.2 keep tests independent even against a long-lived instance.

---

## 6. Test cases

Notation: each case lists **Given / When / Then** in shorthand. All bodies are HTTP JSON unless stated. "Validate schema X" means §5.4 steps 1–5. "Assert ApiError(status, fields)" means §5.4 step 6 with the expected HTTP status, reason phrase, exact `fields` key set (`{}` unless listed), and non-blank message. Every test has a unique ID matching its method name in the suite; parameterized tests report one result per case, and the counts shown match the executed run (150 tests, 149 passed, 1 skipped).

### 6.1 Cabins (E1–E5) — `CabinsApiTest` (22 tests)

| ID / test method | Given | When | Then |
|---|---|---|---|
| `CAB-LIST-01` `listCabinsReturnsOrderedCabinArray` | App running | `GET /api/cabins` | `200`, JSON content type, `CabinResponseList` schema; ids sorted ascending with no duplicates and containing `1,2,3`; seed cabins 1–3 present with exact fields (Canopy/2/650.00, Riverside/4/900.00, Forest Family/6/1200.00) |
| `CAB-GET-01` `getCabinByIdReturnsMatchingCabin` | Seed cabin 1 | `GET /api/cabins/1` | `200`, `assertCabinBody(1, "Canopy", 2, 650.00)` (content type, schema, fields) |
| `CAB-GET-02` `getUnknownCabinReturns404ApiError` | No cabin `999999` | `GET /api/cabins/999999` | `404`, `ApiError(404, {})`, message contains `cabin 999999` and `not found` (case-insensitive) |
| `CAB-GET-03` `getCabinWithNonNumericIdReturns400` | — | `GET /api/cabins/abc` | `400`, `ApiError(400, {id})`, message `Invalid request` |
| `CAB-CREATE-01` `createCabinReturns201LocationAndPersists` | — | `POST /api/cabins` body `{"name":"Test Canopy","sleeps":3,"nightlyRate":750.50}` | `201`, `id > 0`, `Location` path `/api/cabins/{id}` matching body `id`; `assertCabinBody(id, "Test Canopy", 3, 750.50)`; following the `Location` path via `GET` → `200` with same cabin; cabin id present in `GET /api/cabins` (tracked for cleanup) |
| `CAB-CREATE-02` `createCabinWithMissingFieldsReturns400` (4 parameterized cases) | App running; captures current global cabin count | `POST /api/cabins` with: `{}` → fields `{sleeps}`; `{"sleeps":2,"nightlyRate":100}` → `{name}`; `{"name":"X","sleeps":2}` → `{nightlyRate}`; `{"name":"X","nightlyRate":100}` → `{sleeps}` | Each `400`, `ApiError(400, expectedFields)` with that exact key set, message `Invalid request`; global cabin list still has the same size. (Missing primitive `sleeps` fails Jackson binding before Bean Validation, so each body reports its first missing/malformed required field only.) |
| `CAB-CREATE-03` `createCabinWithInvalidFieldValuesReturns400` (4 parameterized cases) | — | `POST /api/cabins`: blank name `"   "` → `{name}`; name of 101 chars → `{name}`; `nightlyRate:-1.00` → `{nightlyRate}`; `sleeps:0` → `{sleeps}` | Each `400`, `ApiError(400, expectedField)`, message `Invalid request` |
| `CAB-CREATE-04` `createCabinWithMalformedOrWrongTypedJsonReturns400` (2 parameterized cases) | — | `POST /api/cabins` with `{`; with `{"name":"X","sleeps":2,"nightlyRate":"free"}` | Each `400`, `ApiError`; `fields` is `{}` for malformed JSON, and `{nightlyRate}` with value `invalid value` for the wrong type; message `Invalid request` |
| `CAB-CREATE-05` `createCabinWithNonJsonContentTypeReturns415` | — | `POST /api/cabins` body `name=Test` with `Content-Type: text/plain` | `415`, `ApiError(415, {})`, message `Unsupported media type` |
| `CAB-UPDATE-01` `updateCabinReturns200AndPersists` | Own cabin created via API: `"Original Cabin"`, sleeps 2, rate 600.00 | `PUT /api/cabins/{id}` body `{"name":"Renamed Cabin","sleeps":4,"nightlyRate":800.00}` | `200`, `assertCabinBody(id, "Renamed Cabin", 4, 800.00)`; subsequent `GET` returns the same updated cabin |
| `CAB-UPDATE-02` `updateUnknownCabinReturns404ApiError` | No cabin `999999` | `PUT /api/cabins/999999` with valid body | `404`, `ApiError(404, {})`, message contains `cabin 999999` and `not found` |
| `CAB-UPDATE-03` `updateCabinWithInvalidInputReturns400` | Own cabin `"Stable Cabin"`, sleeps 2, rate 600.00 | `PUT /api/cabins/{id}` with blank name; separately `nightlyRate:-5.00`; separately non-numeric id `/api/cabins/abc` with valid body | `400` `ApiError`: `{name}` / `{nightlyRate}` / `{id}` respectively; `GET` on own cabin afterward still returns `"Stable Cabin"`, sleeps 2, rate 600.00 (unchanged by the rejected updates) |
| `CAB-UPDATE-04` `updateCabinWithNonJsonContentTypeReturns415` | Own cabin | `PUT /api/cabins/{id}` with `Content-Type: text/plain`, body `name=X` | `415`, `ApiError(415, {})` (message not asserted) |
| `CAB-DELETE-01` `deleteCabinReturns204AndRemovesResource` | Own cabin | `DELETE /api/cabins/{id}`; then `GET /api/cabins/{id}`; then second `DELETE`; then `GET /api/cabins` | `204` with empty body; `GET` → `404` `ApiError(404, {})`; second `DELETE` → `404` `ApiError(404, {})`; id absent from cabin list |
| `CAB-DELETE-02` `deleteUnknownOrNonNumericCabinReturns400Or404` | No cabin `999999` | `DELETE /api/cabins/999999`; `DELETE /api/cabins/abc` | `404` `ApiError(404, {})`; `400` `ApiError(400, {id})` respectively |

### 6.2 Bookings — legacy front-desk CRUD (E6–E10) — `BookingsCrudApiTest` (36 tests)

> Reminder: legacy `POST /api/bookings` and `PUT /api/bookings/{id}` have **no overlap detection, no cabin-capacity enforcement, and no idempotency**. The suite asserts the documented current behaviour (including that a legacy create succeeds even if dates overlap or repeat). Overlap/retry/capacity guarantees are tested on E12 only. Legacy `POST`/`PUT` still validate field rules, date order, and cabin existence.

| ID / test method | Given | When | Then |
|---|---|---|---|
| `BKG-LIST-01` `listBookingsReturnsOrderedArrayContainingSeeds` | App running (captures nothing mutable) | `GET /api/bookings` | `200`, JSON content type, `BookingResponseList` schema; ids sorted ascending with no duplicates and containing `1,2`; seed bookings 1 and 2 present with exact fields (cabin 2, 2026-12-20→23, 3 guests, `Test Guest One`, `0000000001`; cabin 1, 2026-12-27→29, 2 guests, `Test Guest Two`, `0000000002`) |
| `BKG-LIST-02` `listBookingsFilteredByCabinReturnsOnlyThatCabin` | Own cabin with one legacy booking (`2031-04-01→04`, 2 guests, `Kofi Boateng`, `+233244000111`) | `GET /api/bookings?cabinId={ownCabinId}`; `GET /api/bookings?cabinId=2`; `GET /api/bookings?cabinId=987654` | Own filter `200`, `BookingResponseList` schema, ids exactly `[bookingId]`; seed cabin 2 filter `200`, contains booking 1 and every element has `cabinId == 2`; unknown filter `200` with `[]` |
| `BKG-LIST-03` `listBookingsWithNonNumericCabinFilterReturns400` | — | `GET /api/bookings?cabinId=abc` | `400`, `ApiError(400, {cabinId})`, message `Invalid request`, `fields.cabinId` = `invalid value` |
| `BKG-GET-01` `getBookingByIdReturnsMatchingBooking` | Own cabin and legacy booking | `GET /api/bookings/{id}` | `200`, `assertBookingBody` (content type, schema, all fields equal the created booking) |
| `BKG-GET-02` `getUnknownBookingReturns404ApiError` | No booking `999999` | `GET /api/bookings/999999` | `404`, `ApiError(404, {})`, message contains `booking 999999` and `not found` |
| `BKG-GET-03` `getBookingWithNonNumericIdReturns400` | — | `GET /api/bookings/abc` | `400`, `ApiError(400, {id})` (message not asserted) |
| `BKG-CREATE-01` `createBookingReturns201LocationAndPersists` | Own cabin; body `cabinId`, `2031-04-01→2031-04-04`, `guests:2`, `guestName:"Kofi Boateng"`, `phone:"+233244000111"` | `POST /api/bookings` | `201`, `id > 0`, `Location` path `/api/bookings/{id}` matching body `id`; `assertBookingBody` echoes request; follow `Location` via `GET` → `200` same booking; `GET /api/bookings?cabinId={id}` contains the booking |
| `BKG-CREATE-02` `createBookingAppliesNoOverlapOrIdempotencyRules` | Own cabin | `POST /api/bookings` **three times** with the identical body (same cabin and overlapping dates, same guest) | Each returns `201`; the three ids are distinct; `bookingIdsForCabin` contains exactly those three ids. Documents the legacy contract; cleanup removes all three |
| `BKG-CREATE-03` `createBookingWithMissingOrInvalidFieldsReturns400` (15 parameterized single-field cases) | Own cabin (default sleeps 3) | `POST /api/bookings` with: missing `cabinId` → `{cabinId}`; missing `checkIn` → `{checkIn}`; missing `checkOut` → `{checkOut}`; missing `guests` → `{guests}`; `guests:0` → `{guests}`; `guests:-1` → `{guests}`; missing `guestName` → `{guestName}`; `guestName:"   "` → `{guestName}`; 101-char `guestName` → `{guestName}`; missing `phone` → `{phone}`; `phone:""` → `{phone}`; `phone:"12345"` → `{phone}`; `phone:"1234567890123456"` → `{phone}`; `phone:"0244 000 111"` → `{phone}`; `phone:"abcdefg"` → `{phone}` | Each `400`, `ApiError(400, expectedField)` with that exact singleton key set, message `Invalid request`; no booking created for the cabin. (No `{}` case here because missing primitive `guests` reports only `guests`; no over-capacity case because legacy booking does not enforce capacity.) |
| `BKG-CREATE-04` `createBookingWithCheckOutNotAfterCheckInReturns400` (2 parameterized cases) | Own cabin | `POST /api/bookings` with `checkOut == checkIn`; separately `checkOut` one day before `checkIn` | Each `400`, `ApiError(400, {checkOut})`, message `Check-out must be after check-in`, `fields.checkOut` = `must be after check-in`; no booking |
| `BKG-CREATE-05` `createBookingForUnknownCabinReturns404` | No cabin `999999` | `POST /api/bookings` with `cabinId:999999` and otherwise valid fields | `404`, `ApiError(404, {})`, message contains `cabin 999999` and `not found` |
| `BKG-CREATE-06` `createBookingWithMalformedOrWrongTypedJsonReturns400` (3 parameterized cases) | — | `POST /api/bookings` with `{` (fields `{}`); `guests:"two"` (fields `{guests}`); `checkIn:"not-a-date"` (fields `{checkIn}`) | Each `400`, `ApiError(400, expectedFields)`, message `Invalid request`; each reported field value is `invalid value` |
| `BKG-CREATE-07` `createBookingWithNonJsonContentTypeReturns415` | Own cabin | `POST /api/bookings` with `Content-Type: text/plain`, body `not json` | `415`, `ApiError(415, {})` (message not asserted); no booking for the cabin |
| `BKG-UPDATE-01` `updateBookingReturns200AndPersists` | Own cabin, own legacy booking | `PUT /api/bookings/{id}` body changing dates to `2031-05-01→2031-05-03`, `guests:1`, `"Yaa Asantewaa"`, `"0200000009"` | `200`, `assertBookingBody(id, cabinId, 2031-05-01, 2031-05-03, 1, "Yaa Asantewaa", "0200000009")`; subsequent `GET` returns same |
| `BKG-UPDATE-02` `updateBookingAppliesNoOverlapRule` | Own cabin with two legacy bookings: `2031-05-10→12` and `2031-05-15→17` | `PUT /api/bookings/{secondId}` with dates `2031-05-11→13` overlapping the first | `200`, body echoes the overlapping dates; both bookings remain for the cabin (documents legacy contract) |
| `BKG-UPDATE-03` `updateUnknownBookingOrUnknownCabinReturns404` | Own cabin and own legacy booking | `PUT /api/bookings/999999` with valid body; separately `PUT /api/bookings/{ownId}` with `cabinId:999999` | Each `404`, `ApiError(404, {})`; first message contains `booking 999999` and `not found`, second contains `cabin 999999` and `not found`; own booking unchanged |
| `BKG-UPDATE-04` `updateBookingWithInvalidInputReturns400Or415` | Own cabin, own legacy booking | `PUT /api/bookings/{id}`: blank `guestName` → `400 {guestName}`; `phone:"12"` → `400 {phone}`; `checkOut == checkIn` → `400 {checkOut}` with message containing `check-out must be after check-in`; non-numeric id `/api/bookings/abc` with valid body → `400 {id}`; valid body with `Content-Type: text/plain` → `415 ApiError(415, {})` | Stated error shapes; original booking unchanged when fetched afterward |
| `BKG-DELETE-01` `deleteBookingReturns204AndRemovesResource` | Own legacy booking | `DELETE /api/bookings/{id}`; then `GET /api/bookings/{id}`; second `DELETE`; `GET /api/bookings?cabinId={cabinId}`; `GET /api/bookings/{id}/history` | `204` empty body; `GET` → `404` `ApiError(404, {})`; second `DELETE` → `404` `ApiError(404, {})`; id absent from cabin list; history `200` with exactly `CREATED`, `DELETED` (schema/order via `assertHistory`) |
| `BKG-DELETE-02` `deleteUnknownOrNonNumericBookingReturns400Or404` | No booking `999999` | `DELETE /api/bookings/999999`; `DELETE /api/bookings/abc` | `404` `ApiError(404, {})`; `400` `ApiError(400, {id})` |

### 6.3 Retry-safe booking — `POST /api/cabins/{cabinId}/bookings` (E12)

#### 6.3.1 Happy paths and date boundaries — `ReliableBookingValidationTest` (6 tests)

| ID / test method | Given | When | Then |
|---|---|---|---|
| `RBOOK-CREATE-01` `reliableBookingCreatesBookingWithLocationAndHistory` | Own cabin `"Reliable Cabin"` (sleeps 3, rate 700.00) and a fresh key `K` | `POST /api/cabins/{cabinId}/bookings` with `Idempotency-Key: K` and canonical body `2031-03-10→2031-03-13`, 2 guests, `"Ama Mensah"`, `"0244000111"` | `201`, `id > 0`, `Location` path `/api/bookings/{id}` matching body `id`; `assertBookingBody` echoes all fields; follow `Location` via `GET` → `200` same body; `GET /api/bookings?cabinId={id}` contains exactly `[id]`; `GET /api/bookings/{id}/history` has one `CREATED` event with non-null `priceQuote` having `nights:3`, `total:2100.00`, 3 `nightlyRates` (schema/order via `assertHistory`) |
| `RBOOK-CREATE-03` `reliableBookingAcceptsStayOfExactly90Nights` | Own cabin; fresh key | `POST` with `checkIn: 2031-06-01`, `checkOut: 2031-08-30` (exactly 90 nights), 2 guests | `201`, `Location` matching body id, `assertBookingBody` echoes dates; history one `CREATED` with `priceQuote.nights:90`, `total:63000.00`, 90 `nightlyRates` |
| `RBOOK-CREATE-04` `adjacentStaysAreAllowedOnBothSides` | Own cabin with existing reliable booking `[2031-07-10, 2031-07-13)` | `POST` new key for `[2031-07-13, 2031-07-15)`; another new key for `[2031-07-08, 2031-07-10)` | Both `201`; cabin's bookings contain exactly the three ids (existing, after, before); half-open boundary is not an overlap |
| `RBOOK-CREATE-05` `bookingOnDifferentCabinWithSameDatesIsAllowed` | Own cabin A booked reliably `[2031-07-20, 2031-07-23)`; separate own cabin B | `POST` to cabin B with new key and identical dates | `201` on cabin B; cabin A still exactly `[bookingA]`; cabin B exactly `[newId]`; overlap check is per cabin |
| `RBOOK-CREATE-06` `pastAndFarFutureDatesAreAccepted` | Own cabin; fresh keys | `POST` for `2020-01-01→2020-01-03`; separately `POST` for `2035-01-01→2035-01-03` (2 guests each) | Both `201` (contract allows front-desk backfill and far-future dates) |
| `RBOOK-CREATE-07` `validPhoneFormatsAreAccepted` | Own cabin (sleeps 3) | Three sequential 1-guest `POST`s with `guestName:"Phone Guest"` and phones `"1234567"`, `"123456789012345"`, `"+123456789012345"`; dates chained `2031-08-01→2031-08-02`, `2031-08-02→2031-08-04`, `2031-08-04→2031-08-06` | Each `201` and response `phone` equals the submitted phone |

The uppercase/lowercase key-normalisation scenario is in `RetrySafetyTest` as `RBOOK-RETRY-03` (§6.3.2), not in this class.

#### 6.3.2 **R1 — Retry safety (proof tests)** — `RetrySafetyTest` (7 tests)

> **The test that proves the create action is safe under retry:**
> `RetrySafetyTest#repeatedCreateWithSameIdempotencyKeyReplaysOriginalAndCreatesNoDuplicate` (ID `RBOOK-RETRY-01`).
> **The test that proves an overlapping booking is rejected:**
> `OverlapConflictTest#overlappingBookingIsRejectedWith409AndLeavesOriginalBookingUnchanged` (ID `RBOOK-CONFLICT-01`, §6.3.3).
> Both are `@Severity(BLOCKER)`; their `@DisplayName` starts with `PROOF:` and their feature names are `Retry safety — proof` and `Overlap conflict — proof`.

| ID / test method | Given | When | Then |
|---|---|---|---|
| **`RBOOK-RETRY-01`** `repeatedCreateWithSameIdempotencyKeyReplaysOriginalAndCreatesNoDuplicate` | Own cabin `"Retry Proof Cabin"` (sleeps 3, rate 700.00); fresh key K; canonical payload P (`2031-03-10→2031-03-13`, 2 guests, `Ama Mensah`, `0244000111`); cabin starts with no bookings | **Step 1:** POST cabin with K + P → capture `id1`, `Location` path/header, original body map. **Step 2:** send the byte-identical POST again with K. **Step 3:** send it a third time. Then `GET /api/bookings?cabinId=C`, `GET /api/bookings/{id1}`, `GET /api/bookings/{id1}/history` | All three responses `201`, same `id == id1`, `Location` path `/api/bookings/{id1}`, replay `Location` header exactly equal to the first response's header, and replay body map equal to the original body map; `assertBookingBody` holds for all; cabin bookings exactly `[id1]`; `GET /api/bookings/{id1}` → `200` with same body; history exactly one `CREATED` event (retries append no history) |
| `RBOOK-RETRY-02` `concurrentIdenticalRequestsWithSameKeyCreateOnlyOneBooking` | 5 iterations; each with a fresh cabin, fresh key K, canonical payload P for `2031-03-10→2031-03-13` | Fire 5 identical POSTs (same K, same P) concurrently with `Concurrency.runTogether` | Every response is `201` with the same `id`, valid `Location`, and identical body map; each iteration leaves exactly one booking for the cabin (that id) and history has exactly one `CREATED` event |
| `RBOOK-RETRY-03` `replayWithDifferentKeyCaseIsStillTheSameKey` | Own cabin; fresh key K; first create uses `K.toUpperCase()` | Replay the identical request with `K.toLowerCase()` | `201`, same `id` as the first response, `Location` path matches, body map equal to original, cabin bookings exactly one; UUID keys are treated case-insensitively |
| `RBOOK-RETRY-04` `reusingKeyWithDifferentPayloadReturns409AndCreatesNothing` | Own cabins A and B; key K used for a successful create on A (`2031-03-10→13`, 2 guests, `Ama Mensah`, `0244000111`) | Send 4 conflicting requests with key K: (a) same cabin, `guests:1`; (b) same cabin, `guestName` with one trailing space `"Ama Mensah "` (raw fingerprint differs); (c) same cabin, dates `2031-09-10→2031-09-13`; (d) identical payload to **different existing cabin B** | Each `409`, `ApiError(409, {})`, message contains `idempotency-key` and `different request`; cabin A still exactly `[originalId]`; cabin B empty; `GET /api/bookings/{originalId}` body map equal to original; history for `originalId` still one `CREATED` event |
| `RBOOK-RETRY-05` `failedAttemptDoesNotConsumeIdempotencyKey` | **Scenario (a):** own cabin with reliable blocker `2031-09-01→09-04`; **Scenario (b):** no cabin `999999` then a real cabin; **Scenario (c):** own cabin | (a) POST fresh key K1 with overlapping `2031-09-02→09-05` → `409`; delete blocker (`204`); retry **same** K1 + same payload → `201`. (b) POST fresh key K2 with valid payload (`2031-10-01→10-04`) to `/api/cabins/999999/bookings` → `404`; reuse K2 + same payload against a real cabin → `201`. (c) POST fresh key K3 with `checkOut == checkIn` (`2031-11-01`) → `400 {checkOut}`; reuse K3 with corrected dates `2031-11-01→11-04` → `201` | Each first failure returns the stated `ApiError` shape and (where applicable) leaves the cabin's booking list unchanged/empty; each retry with the same key returns `201` with `Location` (where asserted) and leaves exactly one booking (the retried id) for that cabin; final corrected booking's history is `CREATED` |
| `RBOOK-RETRY-06` `replayAfterBookingWasDeletedReturns409` | Own cabin; booking `id1` created with key K (`2031-03-10→13`, canonical payload); `DELETE /api/bookings/{id1}` → `204` | Replay the identical original POST with key K | `409`, `ApiError(409, {})`, message contains `no longer exists`; cabin bookings empty (no ghost recreation); `GET /api/bookings/{id1}` still `404`; history for `id1` is `CREATED`, `DELETED` |
| `RBOOK-RETRY-07` `replayAfterBookingWasUpdatedReturnsOriginalSnapshot` | Own cabin; booking `id1` created with key K + original payload (`2031-03-10→13`, 2 guests, `Ama Mensah`, `0244000111`); front desk updates it via legacy `PUT` to `2031-03-20→22`, 1 guest, `"Updated Guest"`, `"0200000009"` → `200` | Replay the identical original POST with key K + original payload | `201`, `id == id1`, `Location` path `/api/bookings/{id1}`, replay body map equals the **original** stored snapshot (not the updated state); cabin still exactly one booking; history is exactly `CREATED`, `UPDATED`; `GET /api/bookings/{id1}` returns the updated state (`2031-03-20→22`, 1, `Updated Guest`, `0200000009`) |

#### 6.3.3 **R2 — Overlap detection (proof test)** — `OverlapConflictTest` (4 tests)

| ID / test method | Given | When | Then |
|---|---|---|---|
| **`RBOOK-CONFLICT-01`** `overlappingBookingIsRejectedWith409AndLeavesOriginalBookingUnchanged` | Own cabin `"Overlap Proof Cabin"` (sleeps 3, rate 700.00); existing reliable booking B created with dates `[2031-10-10, 2031-10-14)` (2 guests); capture B's body and booking list | **Phase 1:** for each of six overlap shapes with a fresh key and different guest (`Overlap Guest 1`…`6`, phones `0200000101`…`0200000106`): (i) identical `[10-10, 10-14)`; (ii) starts inside `[10-12, 10-16)`; (iii) ends inside `[10-08, 10-12)`; (iv) enclosing `[10-09, 10-15)`; (v) contained one-night `[10-11, 10-12)`; (vi) same check-in, shorter `[10-10, 10-11)`. **Phase 2:** delete B (`204`), then replay the last blocked request (shape vi) with its original key. **Phase 3:** send non-overlapping adjacent `[10-14, 10-16)` with a new key | **Phase 1:** each returns `409`, `ApiError(409, {})`, exact message `Cabin {cabinId} is already booked for the requested dates`; cabin bookings remain exactly `[B]`; `GET /api/bookings/{B}` body map equals the original body; B's history has exactly one `CREATED` event. **Phase 2:** replay returns `201` with `Location` and body echoing `[10-10, 10-11)`, 2 guests, `Overlap Guest 6`, `0200000106` (the blocked key was not consumed). **Phase 3:** adjacent request returns `201`; cabin now has exactly the two bookings (retried and adjacent) |
| `RBOOK-CONFLICT-02` `concurrentDifferentKeysForOverlappingDatesYieldOne201AndOne409` | 5 iterations; each with a fresh cabin, two fresh keys K1/K2, same payload `[2031-11-01, 2031-11-04)` (2 guests) | Fire both POSTs concurrently with `Concurrency.runTogether` | Exactly one response `201` and one `409` (any order); winner has matching `cabinId` and valid `Location`; loser is `ApiError(409, {})` with message containing `already booked`; cabin stores exactly `[winnerId]`; winner history has one `CREATED` event; the loser's key is later reused for non-overlapping `[2031-11-10, 2031-11-12)` (`Second Stay`, `0200000177`) → `201`, leaving exactly the two 201 bookings |
| `RBOOK-CONFLICT-03` `overlapIsRejectedEvenWhenBlockingBookingCameFromLegacyEndpoint` | Own cabin with blocking legacy booking `[2031-12-01, 2031-12-04)` created via `POST /api/bookings` | Reliable POST to the cabin with new key for `[2031-12-03, 2031-12-06)` | `409`, `ApiError(409, {})`, exact message `Cabin {cabinId} is already booked for the requested dates`; cabin still stores exactly the legacy booking; overlap check sees bookings created through either route |
| `RBOOK-CONFLICT-04` `overlapBlocksAcrossDifferentGuestCountsAndNames` | Own cabin with reliable booking `[2032-01-05, 2032-01-08)` (3 guests, `First Guest`, `0200000111`) | Reliable POST with new key, dates `[2032-01-07, 2032-01-09)`, different guests (1 guest, `Second Guest`, `0200000222`) | `409`, `ApiError(409, {})`, message contains `already booked`; cabin still stores exactly the existing booking; conflict depends only on cabin + dates |

#### 6.3.4 Validation, bad input, and not found — `ReliableBookingValidationTest` (38 validation/not-found tests; 44 total in the class including the 6 happy paths in §6.3.1)

Target-cabin cases assert the cabin's booking list is empty/unchanged where stated; `RBOOK-VAL-09` checks the unknown cabin filter is empty. Where a fresh key is supplied to a rejected request, `RBOOK-RETRY-05` separately proves the key remains usable.

| ID / test method | Given | When | Then |
|---|---|---|---|
| `RBOOK-VAL-01` `missingIdempotencyKeyReturns400` | Own cabin; valid canonical body | POST **without** `Idempotency-Key` header | `400`, `ApiError(400, {Idempotency-Key})`, message `Invalid Idempotency-Key header`, `fields["Idempotency-Key"]` contains `must not be blank`; cabin bookings empty |
| `RBOOK-VAL-02` `blankIdempotencyKeyReturns400` | Own cabin; valid body | POST with header `Idempotency-Key: ""` and separately `"   "` | Each `400`, `ApiError(400, {Idempotency-Key})`, message `Invalid Idempotency-Key header`; cabin bookings empty |
| `RBOOK-VAL-03` `nonUuidIdempotencyKeyReturns400` (7 parameterized keys) | Own cabin; valid body; fresh cabin per case | POST with each key: `abc`; `123e4567-e89b-12d3-a456-42661417400` (35 chars); `123e4567e89b12d3a456426614174000` (no hyphens); `{123e4567-e89b-12d3-a456-426614174000}`; `g23e4567-e89b-12d3-a456-426614174000` (non-hex); `123e4567-e89b-12d3-a456-426614174000-extra`; `123e4567-e89b-12d3-a456-4266141740000` (37 chars) | Each `400`, `ApiError(400, {Idempotency-Key})`, message `Invalid Idempotency-Key header`, field value contains `valid uuid`; cabin bookings empty |
| `RBOOK-VAL-04` `invalidReliableBookingBodyReturns400` (17 parameterized cases) | Own cabin; fresh valid key per case | POST with `{}` → fields `{checkIn, checkOut, guests, guestName, phone}`; each single-field omission from the canonical body → `{checkIn}`, `{checkOut}`, `{guests}`, `{guestName}`, `{phone}`; `guests:0` → `{guests}`; `guests:-1` → `{guests}`; `guestName:""` / `"   "` / 101 chars → `{guestName}`; `phone:""` / `"123456"` / `"1234567890123456"` / `"0244 000 111"` / `"abcdefgh"` / `"+123456"` → `{phone}` | Each `400`, `ApiError(400, expectedFields)` with the exact key set above (all 5 for `{}` because `Integer guests` is nullable and reaches Bean Validation), message `Invalid request`; cabin bookings empty. (`guests:2.5` is intentionally not a rejected-input case: JSON integer binding coerces it to 2.) |
| `RBOOK-VAL-05` `checkOutNotAfterCheckInReturns400` (3 parameterized cases) | Own cabin; fresh key | POST `2031-03-10→2031-03-10`; `2031-03-10→2031-03-09`; `2031-03-10→2031-02-08` | Each `400`, `ApiError(400, {checkOut})`, message `Check-out must be after check-in`, `fields.checkOut` = `must be after check-in`; cabin bookings empty |
| `RBOOK-VAL-06` `stayLongerThan90NightsReturns400` | Own cabin; fresh key | POST `checkIn: 2031-02-01`, `checkOut: 2031-05-03` (91 nights) | `400`, `ApiError(400, {checkOut})`, message `Stay exceeds the maximum length`, `fields.checkOut` contains `90` and `nights`; cabin bookings empty. (Exactly 90 nights is `RBOOK-CREATE-03` → `201`.) |
| `RBOOK-VAL-07` `guestsOverCabinCapacityReturns400` | Own cabin with `sleeps:2`, rate 700.00; fresh key | POST `guests:3` with otherwise valid body (`2031-03-10→13`) | `400`, `ApiError(400, {guests})`, message `Guests exceed cabin capacity`, `fields.guests` contains `must not exceed 2`; cabin bookings empty |
| `RBOOK-VAL-08` `malformedOrWrongTypedJsonReturns400` (4 parameterized cases) | Own cabin; fresh key | POST body `{` → fields `{}`; `guests:"two"` → `{guests}`; `checkIn:"10-03-2031"` → `{checkIn}`; `checkOut:"2031-02-30"` → `{checkOut}` | Each `400`, `ApiError(400, expectedFields)`, message `Invalid request`; each listed field value equals `invalid value`; cabin bookings empty |
| `RBOOK-VAL-09` `unknownCabinReturns404` | No cabin `999999`; fresh key; valid body `2031-03-10→13` | POST `/api/cabins/999999/bookings` | `404`, `ApiError(404, {})`, message contains `cabin 999999` and `not found`; `GET /api/bookings?cabinId=999999` returns empty |
| `RBOOK-VAL-10` `nonNumericCabinIdReturns400` | Fresh key; valid body | POST `/api/cabins/abc/bookings` | `400`, `ApiError(400, {cabinId})`, message `Invalid request`, `fields.cabinId` = `invalid value` |
| `RBOOK-VAL-11` `nonJsonContentTypeReturns415` | Own cabin; fresh key; valid body | POST with `Content-Type: text/plain` | `415`, `ApiError(415, {})`, message `Unsupported media type`; cabin bookings empty. (Only `text/plain`; missing `Content-Type` is not a separate case here.) |

The `406 Not Acceptable` case is **not** in this class: over real HTTP the API returns an empty body with no `Content-Type`, so the contract expectation is kept in the `@Disabled` `FrameworkContractTest.unsupportedAcceptHeaderShouldReturn406ApiError()` (ID `FW-406-01`, §6.6; DEF-01).

### 6.4 Booking history (E11) — `BookingHistoryApiTest` (7 tests)

All history assertions use `assertHistory(response, bookingId, types...)`: status `200`, JSON content type, `BookingHistoryResponseList` schema, exact event count and type order, strictly increasing `eventId`, matching `bookingId`, non-null parseable ISO-8601 `occurredAt`, and non-null `booking` snapshot.

| ID / test method | Given | When | Then |
|---|---|---|---|
| `HIST-01` `reliableCreateRecordsOneCreatedEventWithPriceSnapshot` | Own cabin `"History Cabin"` (sleeps 3, rate 700.00); reliable booking `2031-03-10→2031-03-13`, 2 guests, `Ama Mensah`, `0244000111` | `GET /api/bookings/{id}/history` | `assertHistory(..., "CREATED")`; `eventId > 0`; snapshot equals created booking (`id`, `cabinId`, dates, guests 2, guestName, phone); `priceQuote` non-null with `cabinId`, `from:2031-03-10`, `to:2031-03-13`, `nights:3`, `total:2100.00`, 3 `nightlyRates` dated 2031-03-10/11/12 each at 700.00 (tolerance 0.001) |
| `HIST-02` `idempotentReplayAddsNoHistoryEvent` | Own cabin; reliable booking `2031-03-20→22`, 2 guests, `Ama Mensah`, `0244000111` created with key K; history recorded (`eventId`, `occurredAt`) | Replay identical request with key K (`201`, same id); `GET history` | Still exactly one `CREATED` event, with identical `eventId` and `occurredAt` to before |
| `HIST-03` `historyRecordsCreatedUpdatedDeletedAndSurvivesDelete` | Own cabin; reliable booking `2031-03-10→13`, 2 guests, `Ama Mensah`, `0244000111` | Legacy `PUT /api/bookings/{id}` → `2031-03-15→17`, 1 guest, `Updated Guest`, `0200000009` (`200`); then `DELETE /api/bookings/{id}` (`204`); then `GET /api/bookings/{id}/history` | Booking `GET` → `404`; history `assertHistory(..., "CREATED", "UPDATED", "DELETED")`; snapshots: [0] `Ama Mensah` / check-in `2031-03-10`, [1] `Updated Guest` / `2031-03-15`, [2] `Updated Guest` / `2031-03-15`; eventIds strictly increasing; history survives hard delete |
| `HIST-04` `legacyBookingLifecycleAppendsEvents` | Own cabin; legacy booking `2031-04-01→03`, 2 guests, `Ama Mensah`, `0244000111` | Read history after create; legacy `PUT` to `2031-04-05→07`, 2 guests, `Legacy Updated`, same phone (`200`); read history; `DELETE` (`204`); read history | After create: `CREATED`; after update: `CREATED`, `UPDATED`; after delete: `CREATED`, `UPDATED`, `DELETED`; `[1].booking.guestName == "Legacy Updated"` |
| `HIST-05` `overlimitLegacyStayRecordsNullPriceQuote` | Own cabin; legacy booking `2031-01-01→2031-04-02` (91 nights; legacy endpoint accepts it), 2 guests, `Ama Mensah`, `0244000111` | `GET /api/bookings/{id}/history` | `200`, exactly one `CREATED` event; the event contains key `priceQuote` with value `null` |
| `HIST-06` `unknownBookingIdReturns404` | No booking `999999` and no history | `GET /api/bookings/999999/history` | `404`, `ApiError(404, {})`, message contains `booking 999999` and `not found` |
| `HIST-07` `nonNumericIdReturns400` | — | `GET /api/bookings/abc/history` | `400`, `ApiError(400, {id})` (message not asserted) |

### 6.5 Price quote (E13) — `QuoteApiTest` (16 tests)

All happy-path quote assertions use `assertQuoteBody(response, cabinId, from, to, rate)` (status `200`, JSON content type, `PriceQuoteResponse` schema, `cabinId`, `from`, `to`, computed `nights`, `total = rate × nights` within 0.001, `nightlyRates` size == nights, each date consecutive from `from`, each rate equal to `rate` within 0.001).

| ID / test method | Given | When | Then |
|---|---|---|---|
| `QUOTE-01` `quoteForSeedCabinReturnsNightlyBreakdownAndHasNoSideEffects` | Seed cabin 3 (rate 1200.00); capture `bookingIdsForCabin(3)` before | `GET /api/cabins/3/quote?from=2027-01-08&to=2027-01-11` | `assertQuoteBody(3, 2027-01-08, 2027-01-11, 1200.00)`; explicit `nights:3`, `total:3600.00`, 3 `nightlyRates`; cabin 3 booking ids unchanged after the quote (pure read) |
| `QUOTE-02` `quoteForSeedCabinOneUsesItsOwnRate` | Seed cabin 1 (rate 650.00) | `GET /api/cabins/1/quote?from=2031-02-01&to=2031-02-04` | `assertQuoteBody(1, ..., 650.00)`; explicit total `1950.00` |
| `QUOTE-03` `quoteForCreatedCabinReflectsItsRate` | Own created cabin `"Quoted Cabin"` (sleeps 4, rate 725.50) | `GET quote?from=2031-09-28&to=2031-10-02` (4 nights across a month boundary) | `assertQuoteBody(cabinId, ..., 725.50)`; explicit total `2902.00` |
| `QUOTE-04` `quoteForExactly90NightsIsAccepted` | Seed cabin 2 (rate 900.00) | `GET /api/cabins/2/quote?from=2031-01-01&to=2031-04-01` (90 nights) | `assertQuoteBody(2, ..., 900.00)`; explicit `nights:90`, `total:81000.00`, 90 `nightlyRates`, last date `2031-04-01` is exclusive so final night date is `2031-03-31` |
| `QUOTE-05` `quoteForUnknownCabinReturns404` | No cabin `999999` | `GET /api/cabins/999999/quote?from=2031-01-01&to=2031-01-02` | `404`, `ApiError(404, {})`, message contains `cabin 999999` and `not found` |
| `QUOTE-06` `quoteWithoutDatesReturns400NamingBothParameters` | Seed cabin 1 | `GET /api/cabins/1/quote` with no query params | `400`, `ApiError(400, {from, to})`, message `Invalid stay dates`, `fields.from` and `fields.to` both `must not be null` |
| `QUOTE-07` `quoteWithOneMissingDateReturns400NamingThatParameter` | Seed cabin 1 | `GET quote?from=2031-01-01` (missing `to`); separately `?to=2031-01-02` (missing `from`) | `400`, `ApiError(400, {to})` / `(400, {from})` respectively, message `Invalid stay dates`, missing field value `must not be null` |
| `QUOTE-08` `quoteWithMalformedDateReturns400` (4 parameterized queries) | Seed cabin 1 | `from=not-a-date&to=2031-01-02` → `{from}`; `from=2031-01-01&to=2031-02-30` → `{to}`; `from=01-01-2031&to=02-01-2031` → `{from}`; `from=2031-13-01&to=2031-12-02` → `{from}` | Each `400`, `ApiError(400, expectedField)`, message `Invalid request`, that field value equals `invalid value` |
| `QUOTE-09` `quoteWithToNotAfterFromReturns400` (3 parameterized ranges) | Seed cabin 1 | `from=2031-01-01&to=2031-01-01`; `from=2031-01-05&to=2031-01-04`; `from=2031-03-01&to=2031-02-28` | Each `400`, `ApiError(400, {to})`, message `Check-out must be after check-in`, `fields.to` = `must be after check-in` |
| `QUOTE-10` `quoteForMoreThan90NightsReturns400` | Seed cabin 1 | `GET /api/cabins/1/quote?from=2031-01-01&to=2031-04-02` (91 nights) | `400`, `ApiError(400, {to})`, message `Stay exceeds the maximum length`, `fields.to` contains `90` and `nights` |
| `QUOTE-11` `quoteWithNonNumericCabinIdReturns400` | — | `GET /api/cabins/abc/quote?from=2031-01-01&to=2031-01-02` | `400`, `ApiError(400, {cabinId})`, message `Invalid request`, `fields.cabinId` = `invalid value` |

### 6.6 Framework and cross-cutting contract checks — `FrameworkContractTest` (14 tests: 13 passed, 1 skipped)

| ID / test method | Given | When | Then |
|---|---|---|---|
| `FW-404-01` `unknownRouteReturns404ApiError` | — | `GET /api/does-not-exist` | `404`, `ApiError(404, {})`, message `Resource not found` |
| `FW-405-01` `disallowedMethodReturns405WithAllowHeader` (5 parameterized cases) | Seed cabin 1 / booking 1 exist | `PATCH /api/cabins/1`; `DELETE /api/cabins`; `PUT /api/bookings`; `GET /api/cabins/1/bookings`; `DELETE /api/bookings/1/history` | Each `405`, `ApiError(405, {})`, message `Method not allowed`; `Allow` header non-blank and, after splitting on commas and trimming, equals exactly (`containsExactlyInAnyOrder`) `{GET, PUT, DELETE}` / `{GET, POST}` / `{GET, POST}` / `{POST}` / `{GET}` respectively. The live API emits no spaces (e.g. `GET,DELETE,PUT`) |
| `FW-405-02` `disallowedMethodsHaveNoSideEffects` | Own cabin and own legacy booking (`2031-04-01→04`, 2 guests, `Ama Mensah`, `0244000111`) | `DELETE /api/cabins/{cabinId}/quote?from=2031-01-01&to=2031-01-02`; `DELETE /api/bookings/{bookingId}/history`; `PUT /api/bookings` with JSON body `{}` | Each `405` `ApiError(405, {})`; afterward `GET` cabin → `200`, `GET` booking → `200`, history still exactly `CREATED` (disallowed methods delete/change nothing) |
| `FW-415-01` `bodyEndpointsRejectNonJsonContentTypeWith415` | Own cabin and own legacy booking (`2031-05-01→03`); capture global cabin count and cabin booking count | `POST /api/cabins`, `PUT /api/cabins/{id}`, `POST /api/bookings`, `PUT /api/bookings/{id}`, `POST /api/cabins/{cabinId}/bookings` (valid key + reliable body), each with `Content-Type: text/plain` | Each `415`, `ApiError(415, {})`, message `Unsupported media type`; global cabin count unchanged; cabin booking count unchanged |
| `FW-400-01` `nonNumericIdsReturn400NamingTheField` (5 parameterized GETs) | — | `GET /api/cabins/abc` → `id`; `GET /api/cabins/abc/quote?from=2031-01-01&to=2031-01-02` → `cabinId`; `GET /api/bookings/abc` → `id`; `GET /api/bookings/abc/history` → `id`; `GET /api/bookings?cabinId=abc` → `cabinId` | Each `400`, `ApiError(400, expectedField)` with that exact key set, message `Invalid request`, field value `invalid value` |
| `FW-406-01` `unsupportedAcceptHeaderShouldReturn406ApiError` (`@Disabled`, tracked gap) | Seed cabin 1 | `GET /api/cabins/1` with `Accept: application/xml` (single call) | Contract expectation encoded in the disabled test: `406`, `ApiError(406, {})`, non-blank message. **Actual over real HTTP:** status `406` with `Content-Length: 0`, empty body, and no `Content-Type` (DEF-01). The test is disabled with a reason naming the gap and pointing at `GlobalExceptionHandler` / `HttpMediaTypeNotAcceptableException`; enabling it requires fixing the application. Postman request `FW-10` records the actual deviation so the collection stays green |
| `FW-AUDIT-01` `ContractAssertions.assertApiError` (shared helper, not a standalone test) | Every error test | — | Every error response passes through the single helper enforcing §5.4 step 6 (status, JSON content type, `ApiError` schema, fresh timestamp, status/reason, non-blank message, exact `fields` key set of non-blank strings), so no error path can drift to a different envelope |

---

## 7. Response validation checklist (definition of "asserted")

For each test case marked as happy path, the minimum assertions before it can pass are:

- [ ] Expected HTTP status.
- [ ] `Content-Type: application/json` (checked via `startsWith("application/json")`) for JSON bodies; empty body on `204`.
- [ ] For `201`: `Location` header present, path equals `/api/{collection}/{id}` with `id` equal to body `id`, and a follow-up `GET` resolves it where the scenario states one.
- [ ] For `405`: `Allow` header present and the parsed method set exactly correct.
- [ ] Body validated against the generated OpenAPI component schema (types, formats, enums, nested objects/arrays); additional properties are allowed.
- [ ] Every contract field listed in §6 asserted for its expected value (exact for deterministic values; relational/derived for ids, dates, timestamps, totals; money tolerance 0.001).
- [ ] Side effects verified on the API when relevant (persistence via follow-up `GET`, listing, history, or unchanged-before/after counts).
- [ ] For errors: full `ApiError` shape, exact `fields` key set, and message semantics as in §5.4 step 6.

**Tracked exceptions / current-contract notes (asserted deliberately, not weakened assertions):**

- **DEF-01 (`406`)** — the contract expectation is encoded in disabled test `FW-406-01`; the actual empty-body `406` is recorded in Postman `FW-10` and in `docs/TEST_STRATEGY.md`. No active test asserts the non-contract empty-body behaviour on the REST Assured side.
- **Legacy booking endpoints** deliberately do not enforce overlap, capacity, or idempotency; `BKG-CREATE-02`, `BKG-CREATE-03`, and `BKG-UPDATE-02` document the current behaviour.
- **Over-limit legacy stays** are accepted and record `priceQuote: null` in history (`HIST-05`).
- **Replay after update** returns the stored original `201` snapshot while `GET` returns the updated booking and history shows `CREATED`, `UPDATED` (`RBOOK-RETRY-07`).
- **Replay after delete** returns `409` with `... no longer exists` rather than a ghost `201` (`RBOOK-RETRY-06`).
- **Coercion quirk** — `guests: 2.5` is coerced to `2` by JSON integer binding and is intentionally not asserted as a rejection.

---

## 8. Reporting (Allure)

- **Generation:** `allure-junit5` and `allure-rest-assured` **2.35.6** write raw results to `api-tests/target/allure-results` during `mvn test` (configured through Surefire `systemPropertyVariables`). `allure-maven` **2.18.0** with `<reportVersion>2.35.1</reportVersion>` generates the HTML report to `api-tests/target/allure-report` via `mvn allure:report` (or `mvn allure:serve`). The Allure CLI 2.35.1 bundle is cached under `api-tests/.allure/`, which is gitignored.
- **Attachments:** `AllureRestAssured` is registered globally in `BaseApiTest` and attaches each HTTP request/response, including headers and bodies, to the report. Tests carry `@Epic`, `@Feature`, `@Story`, `@Severity`, `@DisplayName`, and selected `@Description` annotations. No `@Step` annotations are used.
- **Behaviour on failure:** test failures still write Allure results. The CI workflow always (`if: always()`) checks that results exist and runs `mvn -B allure:report` from `api-tests/`, then uploads `allure-report` and raw `allure-results` as artifacts. If no results were produced (e.g. tests failed before starting), the report step exits 1 with a clear message; the job remains failed.
- **Categories / executor:** no custom `categories.json` or `executor.json` is configured in the as-built suite; Allure's default categories are used and there is no executor link to the CI run.
- **Environment info:** `BaseApiTest.writeAllureEnvironment()` writes `target/allure-results/environment.properties` before each test with `BASE_URI`, `suite=kakum-lodge-api-tests`, `maxStayNights=90 (default API configuration)`, and `runStarted` (ISO-8601 instant). It does not include an application commit/version.
- **Readability requirements:** every test has a human-readable `@DisplayName`, a feature/story grouping matching §6, and (for key scenarios) a description of the rule it protects. The two BLOCKER proof tests (`RBOOK-RETRY-01`, `RBOOK-CONFLICT-01`) live under features `Retry safety — proof` and `Overlap conflict — proof` and their display names start with `PROOF:`.
- **Artifacts:** the full HTML report is generated locally at `api-tests/target/allure-report/index.html` (open with a static file server or `allure open`) and uploaded by CI; it is **not** committed because the generated report is thousands of files containing raw request/response attachments. The recorded sample summary is committed at `docs/allure-summary.json` and shows **150 total, 149 passed, 1 skipped** from a local run against `http://localhost:9090` (local port 8080 was occupied); CI targets `http://localhost:8080`. CI uploads `allure-report` and `allure-results` with `if-no-files-found: error`, retained 30 days, and uploads the application log on failure (`if-no-files-found: ignore`).

---

## 9. CI/CD pipeline

### 9.1 Dockerfile (test runner, repository root)

- **Build stage (`deps`):** `FROM maven:3.9.16-eclipse-temurin-21 AS deps`; `WORKDIR /work`; copies `api-tests/` into the image; resolves dependencies, plugins, and the Surefire JUnit Platform provider **without running tests**:
  `mvn -B -q dependency:get -Dartifact=org.apache.maven.surefire:surefire-junit-platform:3.5.6 && mvn -B -q -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false test`.
- **Runtime stage:** same pinned base image `maven:3.9.16-eclipse-temurin-21` (JDK 21 + Maven needed to execute the suite); `ENV BASE_URI=http://localhost:8080 HOME=/home/ubuntu MAVEN_OPTS="-Xmx512m"`; `WORKDIR /work`; creates `/work/target/allure-results` and chowns `/work` to the image's existing `ubuntu` user (UID 1000; the GitHub Actions runner is UID 1001, so the CI step runs `chmod 0777` on the bind-mounted results directory to let UID 1000 write Allure results); copies `/root/.m2` from `deps` to `/home/ubuntu/.m2` and `api-tests/` to `/work/`; `USER ubuntu`; `CMD ["mvn", "-B", "-o", "test"]`. The runtime is offline and the container does **not** bundle the application under test — it targets `$BASE_URI`.
- **Exit code and results:** Maven exits non-zero when any test fails, so `docker run` fails loudly. Raw Allure results are written to `/work/target/allure-results`; mount that directory to keep them.
- **`.dockerignore`:** excludes `.git`, `.idea`, `.vscode`, `*.iml`, `target`, `**/target`, `**/.allure`, `docs`, `postman`, `*.md` so the build context is small and reproducible.
- **Local verification:** image built successfully; an offline container run with `BASE_URI=http://host.docker.internal:9090` (and `--add-host=host.docker.internal:host-gateway`) and a bind-mounted results directory passed **150 tests, 0 failures, 0 errors, 1 skipped**, wrote Allure results including `environment.properties`, and propagated non-zero exit codes correctly.

### 9.2 GitHub Actions workflow (`.github/workflows/api-tests.yml`)

**Triggers:** `push` (all branches), `pull_request`, and `workflow_dispatch`. **Permissions:** top-level `contents: read`; the `deploy-allure` job adds `pages: write` and `id-token: write`. **Job `api-tests`:** `runs-on: ubuntu-latest`, `timeout-minutes: 30`. **Job `deploy-allure`:** runs only after `api-tests` succeeds on `main` (`push` or `workflow_dispatch`), in the `github-pages` environment with a `pages` concurrency group.

**Steps:**

1. **Checkout repository** — `actions/checkout@v4`.
2. **Set up JDK 21** — `actions/setup-java@v4`, `distribution: temurin`, `java-version: '21'`, `cache: maven`, cache dependency paths `pom.xml` and `api-tests/pom.xml`.
3. **Build application** — `mvn -B -DskipTests package` (produces `target/cabins-api-1.0.0.jar`).
4. **Start application** — `nohup java -jar target/cabins-api-1.0.0.jar > "$RUNNER_TEMP/app.log" 2>&1 &`, write PID to `$RUNNER_TEMP/app.pid`.
5. **Wait for API readiness** — loop up to 60 attempts, `curl -fsS http://localhost:8080/api/cabins > /dev/null`, then sleep 1 s; on timeout print `$RUNNER_TEMP/app.log` and exit 1.
6. **Build test-runner image** — `docker build -t kakum-lodge-api-tests:ci .`.
7. **Run API tests in Docker** — `mkdir -p api-tests/target/allure-results && chmod 0777 api-tests/target/allure-results` (the runner is UID 1001 while the container user is UID 1000); `docker run --rm --network host -e BASE_URI=http://localhost:8080 -v "$PWD/api-tests/target/allure-results:/work/target/allure-results" kakum-lodge-api-tests:ci`. Any failed test makes this step exit non-zero and fails the job.
8. **Generate Allure report (`if: always()`)** — in `api-tests/`: if `target/allure-results` exists and is non-empty, run `mvn -B allure:report`; otherwise print a clear message and exit 1.
9. **Upload Allure report (`if: always()`)** — `actions/upload-artifact@v4`, name `allure-report`, path `api-tests/target/allure-report`, `if-no-files-found: error`, retention 30 days.
10. **Upload Allure raw results (`if: always()`)** — name `allure-results`, path `api-tests/target/allure-results`, `if-no-files-found: error`, retention 30 days.
11. **Upload application log on failure (`if: failure()`)** — name `application-log`, path `${{ runner.temp }}/app.log`, `if-no-files-found: ignore`, retention 30 days.
12. **Stop application (`if: always()`)** — if `$RUNNER_TEMP/app.pid` exists, `kill "$(cat "$RUNNER_TEMP/app.pid")" || true`.
13. **Upload GitHub Pages artifact (`if: success() && github.ref == 'refs/heads/main'`)** — `actions/upload-pages-artifact@v3` with `path: api-tests/target/allure-report`.

**`deploy-allure` job (GitHub Pages):** checks `GET /repos/{owner}/{repo}/pages` with the workflow token; if Pages is enabled (HTTP `200`), runs `actions/deploy-pages@v4` to publish the report at <https://selom-kwame-amuzu.github.io/Testing-A-Working-API-Kakum-Lodge/>; otherwise emits a warning and skips deployment. Pages is enabled with **Settings → Pages → Source: GitHub Actions**, and the live report was verified deployed in run `51842574009`. The job only runs after `api-tests` succeeds, so a failing suite never publishes.

**Failure semantics:** a failed test makes step 7 exit non-zero; report generation, artifact upload, and app stop still run because of `if: always()`; the job's final conclusion remains **failure**, and `deploy-allure` is skipped because it needs `api-tests`. A compile error, Docker build error, or app-start failure also fails the job (no silent green pipeline). No `continue-on-error` is used on the test step. The Docker image/run command was verified locally, the remote GitHub Actions run was verified green, and the Pages deployment was verified live (`https://selom-kwame-amuzu.github.io/Testing-A-Working-API-Kakum-Lodge/` returns `200` with the Allure report).

### 9.3 Postman in the workflow?

Postman/Newman is **not** the gate. The collection lives in `postman/` and can be run headless (`npx --yes newman@6.2.1 run ...`) or imported into Postman for exploration, but CI pass/fail is defined solely by the REST Assured suite and the Allure artifacts.

---

## 10. Execution history and commit sequencing

The original baseline plan (§ v1.0) was committed before the suite. This v1.1 reconciliation matches the delivered work. Meaningful incremental history (Conventional Commits):

1. `e6b6688` `chore: add starter Kakum Lodge booking API baseline` — application baseline (pre-existing).
2. `53a2c2c` `docs: add API test plan for Kakum Lodge booking API` — test plan baseline.
3. `chore: scaffold Maven REST Assured test project with pinned dependencies` — `api-tests/pom.xml`, schema generator, pinned contract and 12 schemas, support classes (`BaseApiTest`, `TestData`, `ContractAssertions`, `Concurrency`), `.gitignore` `.allure/` entry.
4. `test: cover cabins endpoints` — `CabinsApiTest` (E1–E5).
5. `test: cover legacy booking CRUD and history` — `BookingsCrudApiTest` (E6–E10) and `BookingHistoryApiTest` (E11).
6. `test: cover reliable booking validation and quotes` — `ReliableBookingValidationTest` (E12 happy/validation) and `QuoteApiTest` (E13).
7. `test: prove retry safety and overlap conflicts` — `RetrySafetyTest` (R1) and `OverlapConflictTest` (R2).
8. `test: cover framework HTTP contract and known 406 gap` — `FrameworkContractTest` (E14 incl. disabled DEF-01 test).
9. `chore: add Postman collection and environment` — `postman/` collection, local environment, and README.
10. `ci: add Dockerfile and GitHub Actions workflow for API tests` — root `Dockerfile`, `.dockerignore`, `.github/workflows/api-tests.yml`, and `api-tests/README.md` with full local/Docker/CI usage.
11. `docs: add test strategy and Allure sample summary` — `docs/TEST_STRATEGY.md` and `docs/allure-summary.json`.
12. `docs: reconcile test plan with as-built suite` — this `TEST_PLAN.md` v1.1.
13. `docs: point README at API test deliverables` — short QA deliverables section in the root `README.md`.

---

## 11. Entry / exit criteria and defect handling

### Entry criteria

- Application builds and starts on the target commit; `GET /api/cabins` returns `200`.
- The pinned contract copy `api-tests/src/test/resources/contract/openapi.json` and generated schemas match the `openapi.json` at the commit under test (updated deliberately via `python api-tests/tools/generate_schemas.py` from the repository root). An automated live `/v3/api-docs` drift diff is **not** implemented; it is listed as a follow-up.
- Maven project compiles cleanly with pinned dependencies (`mvn -B test-compile`).
- Fresh state available for the run (new app process in CI; tests are self-isolating and clean up their own cabins/bookings locally).

### Exit criteria (release gate)

- 100% of cases in §6 executed; **150 tests, 149 passed, 0 failed, 0 errors, 1 skipped**. Parameterized cases count individually. The single skipped test is the tracked, justified DEF-01 contract test (`FW-406-01`); no other case is skipped or excluded.
- Specifically: `RBOOK-RETRY-01` and `RBOOK-RETRY-02`, and `RBOOK-CONFLICT-01` and `RBOOK-CONFLICT-02`, pass — the retry-safety and overlap guarantees are non-negotiable blockers.
- Allure report generated and attached as a CI artifact (`allure-report` + raw `allure-results`), showing the BLOCKER tests and any failure detail; sample run statistics recorded in `docs/allure-summary.json` and full HTML generated locally at `api-tests/target/allure-report/index.html`.
- Contract-drift check: schemas generated from the pinned contract are used for every response; an automated live drift diff remains a documented follow-up rather than a current exit gate.

### Defect handling

- **DEF-01 (tracked defect, `406 Not Acceptable`):** `openapi.json` promises `406` with the standard `ApiError` JSON envelope. Over real HTTP the API returns `406` with `Content-Length: 0` and no `Content-Type`; for reliable create it can visibly create the booking before content negotiation produces the `406`. Handling: `FW-406-01` encodes the contract expectation and is `@Disabled` with a reason naming the gap; Postman `FW-10` records the actual deviation; `docs/TEST_STRATEGY.md` documents impact and the suggested fix (map `HttpMediaTypeNotAcceptableException` through `GlobalExceptionHandler`, then enable the test and update FW-10). No assertion was weakened and the application was not edited.
- **General rule:** a failing test is a reported finding with test id, request, expected vs actual, and the Allure attachment. **Never** weaken an assertion or edit the application to make a test pass; if the contract intentionally changed, update the pinned contract snapshot and the affected tests in a reviewed commit with rationale.
- **Severity mapping:** `BLOCKER` — retry duplicate, overlap accepted, data loss/corruption, daily happy path broken; `CRITICAL` — contract status/header/error-shape regression, validation gap; `NORMAL` — message wording, edge boundary; `MINOR` — cosmetic/message-only differences where shape and fields are correct.
- **Flaky concurrency tests** are investigated: repeat with more iterations to distinguish a real race (product defect) from a harness issue; concurrency test failures are never ignored.

---

## 12. Traceability matrix (rubric → plan)

| Deliverable | Where in this plan / repository |
|---|---|
| Endpoints and methods in scope | §2.1 (E1–E14), §6 |
| Tools used (Postman, REST Assured) and why | §3, §4.3; `api-tests/pom.xml`; `postman/README.md` |
| Exact test proving retry safety | §6.3.2, **`RBOOK-RETRY-01`** `RetrySafetyTest#repeatedCreateWithSameIdempotencyKeyReplaysOriginalAndCreatesNoDuplicate` (plus concurrent `RBOOK-RETRY-02`) |
| Exact test proving overlap rejection | §6.3.3, **`RBOOK-CONFLICT-01`** `OverlapConflictTest#overlappingBookingIsRejectedWith409AndLeavesOriginalBookingUnchanged` (plus concurrent `RBOOK-CONFLICT-02`) |
| Happy path + error paths per endpoint (invalid input, unknown cabin/booking, overlap, duplicate create) | §6.1–§6.6 |
| Status, headers (`Location`, `Allow`, `Content-Type`), full body vs OpenAPI | §5.4, §7; `ContractAssertions.java` |
| Additive-field tolerance (seasonal pricing) | §2.2, §5.4 steps 4–7, R5; `tools/generate_schemas.py` |
| Maven setup, pinned dependencies, structure | §3, §5.1; `api-tests/pom.xml` |
| Dockerfile and GitHub Actions (every push, fail on test failure, artifacts) | §9.1–§9.2; root `Dockerfile`, `.dockerignore`, `.github/workflows/api-tests.yml` |
| Allure report (pass/fail, failure detail, artifact) | §8; recorded sample summary `docs/allure-summary.json` (150 total / 149 passed / 1 skipped); full HTML generated locally at `api-tests/target/allure-report/index.html`; CI uploads `allure-report` and `allure-results` |
| Test independence and executable detail | §4.2, §5.3, §5.5, §6; `BaseApiTest.java`, `Concurrency.java` |
| Companion Postman collection + environment | §4.3; `postman/Kakum-Lodge-Bookings.postman_collection.json`, `postman/Kakum-Lodge.local.postman_environment.json` (74 requests, 209 assertions) |
| Strategy/rationale note and observed API behaviours | `docs/TEST_STRATEGY.md`; §6 notes |
| Known gap / defect handling | §7, §8, §11; DEF-01 (`FW-406-01`, Postman `FW-10`, `docs/TEST_STRATEGY.md`) |

