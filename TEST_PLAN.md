# API Test Plan — Kakum Lodge Cabins & Bookings API

**Version:** 1.0 (test plan baseline)
**Date:** 2026-12-25
**Author:** QA Engineer (API Testing Fundamentals lab)
**System under test:** Kakum Lodge Cabins API (`com.kakum.lodge`, Spring Boot 4.1, JDK 21, in-memory repositories)
**Contract source of truth:** `openapi.json` (OpenAPI 3.1.0, also served live at `GET /v3/api-docs`) and `API_DESIGN.md`
**Companion documents:** `README.md` (how to run the app), `API_DESIGN.md` (retry contract), `DESIGN_RATIONALE.md`, `TEST_NOTE.md` (what the application's own unit tests cover)

> This plan covers **black-box API testing only**. The application source code, its configuration, and its existing unit tests are **not modified**. All work lives in a separate Maven test project, a Postman collection, a Dockerfile, and a GitHub Actions workflow.

---

## 1. Objective and risk focus

The front desk depends on this API daily. The manager needs an automated suite that runs on every change, before release, and fails loudly when any of these regressions occurs:

| # | Business risk | How the suite catches it |
|---|---|---|
| R1 | **A retried create request creates a duplicate booking** (double-booking incident) | `RetrySafetyTest` — identical request + same `Idempotency-Key` replays the original `201` and leaves exactly one booking and one history event; concurrent identical retries also produce one booking |
| R2 | **An overlapping stay is accepted for the same cabin** | `OverlapConflictTest` — overlapping date ranges return `409 Conflict` with the `ApiError` shape and no booking is stored; concurrent different keys produce one `201` and one `409` |
| R3 | **An existing endpoint changes its contract silently** (status codes, headers, payload shape, validation) | Contract assertions on status, relevant headers (`Location`, `Allow`, `Content-Type`), and body validated against the OpenAPI schemas for every endpoint in scope |
| R4 | **Error responses lose the standard `ApiError` shape** | Every negative case asserts `{timestamp, status, error, message, fields}`, including framework errors (`400`, `404`, `405`, `406`, `409`, `415`) |
| R5 | **A framework upgrade or refactor breaks additive evolution** (e.g. seasonal pricing adds response fields) | Bodies are validated as JSON Schema against `openapi.json` and then field-by-field on contract fields; tests never compare raw JSON text, never require "no other fields", and never assert exact key counts |
| R6 | **A regression reaches the front desk because testing was manual** | GitHub Actions runs the suite in Docker on every push and pull request, fails the job on any failed test, and publishes the Allure report as an artifact even on failure |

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
| E8 | POST | `/api/bookings` | Legacy front-desk create (no overlap or idempotency rules) | `201` + `Location` + `BookingResponse` | `400`, `404`, `405`, `406`, `415` |
| E9 | PUT | `/api/bookings/{id}` | Legacy front-desk replace (no overlap rule) | `200` `BookingResponse` | `400`, `404`, `405`, `406`, `415` |
| E10 | DELETE | `/api/bookings/{id}` | Legacy front-desk hard delete | `204` no body | `400`, `404`, `405`, `406` |
| E11 | GET | `/api/bookings/{id}/history` | Append-only audit history, survives delete | `200` array of `BookingHistoryResponse` | `400`, `404`, `405`, `406` |
| E12 | POST | `/api/cabins/{cabinId}/bookings` | **Retry-safe create** (requires `Idempotency-Key` UUID header) | `201` + `Location` + `BookingResponse` (original or replay) | `400`, `404`, `405`, `406`, `409`, `415` |
| E13 | GET | `/api/cabins/{cabinId}/quote?from=&to=` | Price a stay without creating a booking | `200` `PriceQuoteResponse` | `400`, `404`, `405`, `406` |
| E14 | any | unknown route (e.g. `/api/does-not-exist`) and wrong methods on known routes | Framework error envelope checks | — | `404`, `405`, `406`, `415` |

### 2.2 Explicitly out of scope (and why)

- **Seasonal pricing correctness** — not implemented yet; only the pricing seam exists. The suite protects the current flat-rate contract (`nightlyRate × nights`) and tolerates additive fields (see §6.4). When seasonal pricing ships, only pricing-value assertions should need updating.
- **Persistence across restarts / multi-instance behaviour** — storage is in memory by design; idempotency records and history do not survive a restart.
- **Idempotency-key expiry/TTL** — not implemented; keys live for the process lifetime.
- **Real network failure modes** (timeouts, dropped responses, proxies, client retry loops) — retry is simulated by repeating HTTP requests; concurrency is exercised with parallel threads against the running server.
- **Performance, load, soak, and security testing** (authn/authz, rate limiting, TLS) — not part of this API contract.
- **Modifying or "fixing" the application** — a failing test is a finding to report, never a reason to edit `src/main`, `pom.xml`, configuration, or seed data of the application.
- **Overlap/idempotency on the legacy endpoints** — `POST /api/bookings` and `PUT /api/bookings/{id}` intentionally do not enforce these rules. Tests document the current contract and must **not** expect `409` from E8/E9.

### 2.3 Assumptions and dependencies

- JDK 21 and Maven are available (locally, and inside the container image).
- The application is started separately (locally by the developer, in CI by the workflow) on a clean in-memory state. No test starts or stops the application or imports application classes.
- Default configuration: `server.port=8080`, `booking.max-stay-nights=90`.
- Seed data present at startup:
  - Cabins: `1` Canopy (sleeps 2, rate 650.00), `2` Riverside (sleeps 4, rate 900.00), `3` Forest Family (sleeps 6, rate 1200.00).
  - Bookings: `1` cabin 2, 2026-12-20 → 2026-12-23, 3 guests, `Test Guest One`, `0000000001`; `2` cabin 1, 2026-12-27 → 2026-12-29, 2 guests, `Test Guest Two`, `0000000002`.
- Timestamps, generated ids, and `Location` host/port are **not** hard-coded; assertions are relational (see §6.3).

---

## 3. Tools

| Layer | Tool (version pinned in the test project) | Use |
|---|---|---|
| API test framework | **REST Assured 5.5.x** | HTTP requests, header/body/status assertions, JSON Schema validation, request/response logging |
| Test runner | **JUnit 5 (Jupiter)** | Test lifecycle, parameterized tests, `@Tag` grouping, independence per test method |
| Assertions | **AssertJ** (plus REST Assured Hamcrest matchers) | Readable `given/when/then` assertions on extracted values |
| Contract validation | `json-schema-validator` (REST Assured module) driven by schemas extracted from `openapi.json`, stored under `src/test/resources/schemas/` | Validate response bodies against `CabinResponse`, `BookingResponse`, `PriceQuoteResponse`, `BookingHistoryResponse`, `ApiError` |
| Test data / JSON | Jackson `ObjectMapper` | Build request payloads, reuse canonical fixtures |
| Reporting | **Allure** (`allure-junit5`, `allure-rest-assured`) + `allure-maven` plugin | Pass/fail per test, steps, severity, request/response attachments on failure |
| Build | **Maven 3.9.x**, `maven-surefire-plugin`, `maven-failsafe-plugin` (if separated) | Standard `src/test/java` layout; `mvn test` runs the suite |
| Exploration | **Postman** collection + environment (`postman/`) | Manual exploration and sanity checks of the same endpoints; optional Newman smoke run, **not** the pipeline gate |
| Containerisation | **Docker** (multi-stage `maven:3.9-eclipse-temurin-21` → JRE 21 test-runner image) | Runs the suite in CI against `BASE_URI` |
| CI/CD | **GitHub Actions** (`.github/workflows/api-tests.yml`) | Runs on every push/PR, fails on test failure, uploads Allure results and report |
| Source control | Git / GitHub | Meaningful incremental commits (plan → fixtures → tests per endpoint → reporting → Docker/CI → sample report) |

**Why REST Assured for the pipeline and Postman for exploration:** REST Assured keeps the assertions in version-controlled code, integrates with JUnit/Allure/Maven/Docker, and lets a reviewer see exactly what is asserted. Postman is faster for poking at a live instance and sharing a request collection with the front-desk/back-end team, but it is not the release gate.

---

## 4. Test environment and data strategy

### 4.1 Environment

| Item | Value |
|---|---|
| Base URI | `BASE_URI` environment variable, default `http://localhost:8080` (REST Assured `baseURI`), override with `-DBASE_URI=...` or container env |
| Application under test | Started independently; CI starts it from the application repository at the commit under test, then waits for `GET /api/cabins` to return `200` (retry loop, 60 s timeout) before running tests |
| Contract file | A pinned copy of the application's `openapi.json` at the tested commit, copied into `src/test/resources/contract/openapi.json`; tests read schemas from it |
| Local run | `mvn test` with the app running on `localhost:8080` for a **fresh** run recommended; tests are also self-isolating (below) |
| CI run | Fresh application process → deterministic empty idempotency/history state; suite runs in Docker on the same runner network |

### 4.2 Test data rules (independence)

Because storage is in-memory and shared, **every test creates what it needs and scopes assertions to its own data**:

1. **Dedicated cabin per test.** A helper `createCabin(name, sleeps, nightlyRate)` (via `POST /api/cabins`) returns a fresh cabin id. Booking tests and cabin-mutation tests never write to seed cabins 1–3. Read-only tests may assert seed cabins.
2. **Unique future dates per test.** Use 2030+ ranges (e.g. `2031-03-10 → 2031-03-13`), allocated per test case so no two tests can overlap each other. Past dates are allowed by the API but are avoided except where a test explicitly exercises that rule.
3. **Scoped counts.** "Exactly one booking exists" is asserted with `GET /api/bookings?cabinId={ownCabinId}` and `GET /api/bookings/{id}`, never by comparing the global booking list length.
4. **No global counters.** IDs are captured from responses (or the `Location` header), never assumed.
5. **Cleanup.** In `@AfterEach`, delete created bookings, then delete the created cabin (front-desk `DELETE` endpoints). Cleanup runs even when an assertion fails. If cleanup fails because a test intentionally deleted the resource, the second delete's `404` is ignored.
6. **No ordering dependency.** Tests pass individually in any order and in parallel-safe separate cabins; no test depends on another test's side effects. Total booking counts for a cabin are captured *before* the action when a "no change" assertion is needed.
7. **Known API quirk to respect:** `DELETE /api/cabins/{id}` does not delete the cabin's bookings. Cleanup deletes bookings first; tests do not assume cascading.
8. **Fixed fixture values.** Canonical happy-path payload for the reliable create:
   ```json
   {"checkIn":"2031-03-10","checkOut":"2031-03-13","guests":2,"guestName":"Ama Mensah","phone":"0244000111"}
   ```
   for a cabin with `sleeps >= 2`. A fresh UUIDv4 `Idempotency-Key` is generated per test (`UUID.randomUUID()`), and captured in variables when a retry must reuse it.

### 4.3 Postman environment

Collection variables: `baseUrl` (default `http://localhost:8080`), `cabinId`, `bookingId`, `idempotencyKey`, `checkIn`, `checkOut`. A collection-level pre-request script generates a UUID for `idempotencyKey` only when the variable is empty, so a request can be resent with **Send** and reuse the key to demonstrate replay. The same collection is exported to `postman/Kakum-Lodge-Bookings.postman_collection.json` with the matching environment file.

---

## 5. Test suite design (Maven project)

### 5.1 Project layout

The test suite is its own Maven project, kept separate from the application's `pom.xml` and `src/main` (for example under `api-tests/` in this repository, or in its own repository). The layout below is the suite's own root; this plan lives at the repository root as `TEST_PLAN.md`.

```
kakum-lodge-api-tests/
├── pom.xml                          # all dependency versions pinned via <properties>; no RELEASE/LATEST
├── Dockerfile
├── src/test/java/com/kakum/lodge/api/
│   ├── support/BaseApiTest.java     # baseURI, filters (Allure, logging on failure), schema helper, fixtures, cleanup
│   ├── support/TestData.java        # request builders, unique-date allocator
│   ├── support/ContractAssertions.java  # ApiError + header + schema assertion helpers
│   ├── CabinsApiTest.java           # E1–E5
│   ├── BookingsCrudApiTest.java     # E6–E10
│   ├── BookingHistoryApiTest.java   # E11
│   ├── RetrySafetyTest.java         # E12 retry/idempotency (R1)
│   ├── OverlapConflictTest.java     # E12 overlap (R2)
│   ├── ReliableBookingValidationTest.java # E12 validation, 400/404/415
│   ├── QuoteApiTest.java            # E13
│   └── FrameworkContractTest.java   # E14 404/405/406/415 + uniform ApiError
├── src/test/resources/
│   ├── contract/openapi.json        # pinned OpenAPI snapshot
│   ├── schemas/*.json               # extracted component schemas (generated, checked in)
│   ├── fixtures/*.json              # canonical payloads
│   ├── allure/categories.json       # defect categories (product vs test defects)
│   ├── allure/environment.properties (generated at run time)
│   ├── junit-platform.properties    # parallel execution disabled for booking-date isolation; see §5.5
│   └── logback-test.xml
├── postman/
│   ├── Kakum-Lodge-Bookings.postman_collection.json
│   └── Kakum-Lodge.local.postman_environment.json
├── docs/
│   ├── TEST_STRATEGY.md / rationale
│   └── allure-report/               # sample generated report (index.html + data + widgets)
├── .github/workflows/api-tests.yml
├── .dockerignore
└── README.md                        # how to run locally, in Docker, and read the report
```

**Dependency management rules:** every dependency declares an explicit version property (e.g. `<rest-assured.version>5.5.0</rest-assured.version>`, `<junit.version>5.11.4</junit.version>`, matching Allure/Jackson versions); no version ranges, no `LATEST`/`RELEASE`, no unmanaged transitive drift; `mvn dependency:tree` is reviewed when adding a dependency. Maven Compiler set to release 21.

### 5.2 Test style — given / when / then

Every test is written as three labelled blocks with a business-readable `@DisplayName`, e.g.:

```java
@Test
@DisplayName("Retrying an identical create with the same Idempotency-Key replays 201 and creates no duplicate")
void repeatedCreateWithSameKeyReplaysOriginalAndCreatesNoDuplicate() {
    // given: a cabin and one successful booking made with key K
    // when:  the exact same request is sent again with key K (twice)
    // then:  each response is 201, Location and body equal the original, and the cabin has exactly one booking
}
```

Allure annotations: `@Epic("Kakum Lodge API")`, `@Feature` per resource (`Cabins`, `Bookings`, `Retry-safe booking`, `Overlap detection`, `Validation`, `Quote`, `History`, `Framework errors`), `@Story` per scenario group, `@Severity` (`BLOCKER` for retry-safety, overlap, and daily happy paths; `CRITICAL`/`NORMAL` otherwise). On failure, the `AllureRestAssured` filter attaches the full request and response (method, URL, headers, body) to the report.

### 5.3 Concurrency tests

- Implemented with `ExecutorService` + `CountDownLatch` so both requests start together, using independent REST Assured request specs (REST Assured's static DSL is not thread-safe for shared specs).
- Each concurrency test is repeated (e.g. 5 iterations) with a fresh cabin/dates per iteration to make races observable, and has a bounded timeout (e.g. 10 s) so a deadlock fails the test rather than hanging CI.
- Concurrency tests are tagged `@Tag("concurrency")` but run in the default suite (they are part of R1/R2). CI does not exclude them.

### 5.4 Contract validation approach (how "full response body" is checked without brittleness)

For **every** response:

1. **Status code** equals the scenario's expected code.
2. **Content-Type** is `application/json` (for all bodies) where a body is expected; `204` responses have an empty body.
3. **Relevant headers:**
   - `Location` on every `201` (`POST /api/cabins`, `POST /api/bookings`, `POST /api/cabins/{cabinId}/bookings`): must be an absolute or relative URI whose path is `/api/cabins/{id}` or `/api/bookings/{id}` with the `{id}` equal to the body's `id`; a follow-up `GET` on that path must return `200` with the same resource. The host/port is not hard-coded.
   - `Allow` header on `405`, containing the supported method(s) for that path (e.g. `GET, POST` for `/api/cabins`).
   - `Idempotency-Key` replay must preserve the original `Location` value/path and body (including `id`).
4. **Body schema validation** against the matching schema from `openapi.json`:
   - `CabinResponse`, `BookingResponse`, `PriceQuoteResponse`, `BookingHistoryResponse`, `NightlyRateResponse`, `ApiError`; arrays validated element-by-element.
   - Schema validation is **structural**: required properties, types, formats (`int64`, `int32`, `date`, `date-time`, `uuid` pattern), enums (`CREATED|UPDATED|DELETED`). `additionalProperties` stays at the OpenAPI default (allowed) — a new field such as a seasonal price breakdown must **not** fail these tests.
5. **Field-level value assertions** on every contract field the scenario cares about (not just "not null"): e.g. for `BookingResponse`, `cabinId` equals the path/request cabin, `checkIn`/`checkOut` echo the requested ISO dates, `guests`, `guestName`, `phone` echo the request, `id > 0`. For `CabinResponse`: `id`, `name`, `sleeps`, `nightlyRate` (numeric comparison with tolerance of 0.001). For `PriceQuoteResponse`: `cabinId`, `from`, `to`, `nights`, `total` (= rate × nights, numeric tolerance), `nightlyRates` size == `nights`, each `date` is consecutive from `from`, each `rate` equals the cabin rate, and `to` is exclusive.
6. **`ApiError` shape assertions** (every error path, including framework errors):
   - `timestamp` parses as an ISO-8601 instant (UTC offset `Z` or offset), and is "recent" (between test start minus 60 s and now plus 60 s) — not a fixed value.
   - `status` is an integer equal to the HTTP status.
   - `error` equals the HTTP reason phrase (`Bad Request`, `Not Found`, `Conflict`, `Method Not Allowed`, `Unsupported Media Type`, `Not Acceptable`, `Internal Server Error`).
   - `message` is a non-blank string. Where the contract names a message or a meaningful keyword, assert a **case-insensitive substring**, never an exact full sentence: e.g. unknown cabin message contains the cabin id and `not found`; overlap message mentions the cabin (or `already booked`); key conflict message mentions `Idempotency-Key`; deleted-booking replay mentions `no longer exists`; validation message is `Invalid request` for bean-validation/JSON failures.
   - `fields` is a JSON object mapping field/header names to non-blank strings. For validation failures assert the **exact key set** and that each value is non-blank (or specific stable substrings like `must be after check-in`, `must be at most 90 nights`); for `404`/`405`/`406`/`409`/`415`/`500` assert `fields` is `{}`.
7. **Exact-value assertions** are allowed for deterministic domain values (seed cabin fields, echoed request fields, quote totals, date/nights arithmetic, enum values). They are **not** used on timestamps, ids, or the set of keys present in a response object.
8. **Optional known fields** (e.g. `BookingHistoryResponse.priceQuote` may be `null` per contract) are asserted for presence and nullability per scenario.

### 5.5 Parallelism and isolation

Maven Surefire runs test classes sequentially by default (no parallel execution) because booking overlap and idempotency are stateful across the shared in-memory API. Within a class, each test uses its own cabin and date window, so failures are isolated. CI starts a fresh app process per run, so repeated runs are deterministic; locally, a developer can restart the app for a pristine state, though the data rules in §4.2 keep tests independent anyway.

---

## 6. Test cases

Notation: each case lists **Given / When / Then** in shorthand. All bodies are HTTP JSON. "Validate schema X" means §5.4 steps 1–5. "Assert ApiError(status, fields)" means §5.4 step 6 with the expected HTTP status, reason phrase, and the stated `fields` keys (`{}` unless listed). Every test has a unique ID matching its method name in the suite.

### 6.1 Cabins (E1–E5) — `CabinsApiTest`

| ID / test method | Given | When | Then |
|---|---|---|---|
| `CAB-LIST-01` `listCabinsReturnsOrderedCabinArray` | Clean app | `GET /api/cabins` | `200`, JSON array validated as `CabinResponse[]`; ids strictly ascending; seed cabins 1–3 present with exact fields (Canopy/2/650.00, Riverside/4/900.00, Forest Family/6/1200.00); `Content-Type` JSON |
| `CAB-GET-01` `getCabinByIdReturnsMatchingCabin` | Seed cabin 1 | `GET /api/cabins/1` | `200`, schema `CabinResponse`, body `{id:1, name:"Canopy", sleeps:2, nightlyRate:650.00}` |
| `CAB-GET-02` `getUnknownCabinReturns404ApiError` | No cabin `999999` | `GET /api/cabins/999999` | `404`, Assert `ApiError(404, {})`, message contains `Cabin 999999` and `not found` (case-insensitive) |
| `CAB-GET-03` `getCabinWithNonNumericIdReturns400` | — | `GET /api/cabins/abc` | `400`, `ApiError(400, {id})`, message `Invalid request` |
| `CAB-CREATE-01` `createCabinReturns201LocationAndPersists` | — | `POST /api/cabins` body `{"name":"Test Canopy","sleeps":3,"nightlyRate":750.50}` | `201`, `Location` path `/api/cabins/{id}` matching body `id`; schema `CabinResponse`; echoed fields exact (rate numeric 750.50); following `Location` via `GET` returns `200` with identical body; appears in `GET /api/cabins` |
| `CAB-CREATE-02` `createCabinWithMissingRequiredFieldsReturns400` | — | `POST /api/cabins` with each of: `{}`; `{"nightlyRate":100}` (missing `name`); `{"name":"X"}` (missing `nightlyRate`). Note: `sleeps` is a primitive `int` with `@Min(1)`, so omitting it reports a `sleeps` field error too | Each `400`, `ApiError(400, expectedFields)` with exact key sets: `{}` → `{name, sleeps, nightlyRate}`; `{"nightlyRate":100}` → `{name, sleeps}`; `{"name":"X"}` → `{sleeps, nightlyRate}`; `message` `Invalid request`; nothing created |
| `CAB-CREATE-03` `createCabinWithInvalidFieldValuesReturns400` | — | Parameterized: blank name `"  "`; name of 101 chars; `nightlyRate:-1`; `sleeps:0` (and omitted `sleeps`, which defaults to 0) | `400`, `ApiError(400, ...)` with key `name` / `name` / `nightlyRate` / `sleeps` respectively; fields non-blank |
| `CAB-CREATE-04` `createCabinWithMalformedOrWrongTypedJsonReturns400` | — | `POST /api/cabins` with `{` (malformed); `{"name":"X","nightlyRate":"free"}` | `400`, `ApiError` (`fields` `{}` for malformed JSON; `{"nightlyRate":"invalid value"}` for wrong type); no cabin created |
| `CAB-CREATE-05` `createCabinWithNonJsonContentTypeReturns415` | — | `POST /api/cabins` body `name=X` with `Content-Type: text/plain` | `415`, `ApiError(415, {})`, message `Unsupported media type` |
| `CAB-UPDATE-01` `updateCabinReturns200AndPersists` | Own cabin created via E3 | `PUT /api/cabins/{id}` body `{"name":"Renamed","sleeps":4,"nightlyRate":800.00}` | `200`, schema `CabinResponse`, body `{id, "Renamed", 4, 800.00}`; subsequent `GET` returns same |
| `CAB-UPDATE-02` `updateUnknownCabinReturns404ApiError` | No cabin `999999` | `PUT /api/cabins/999999` with valid body | `404`, `ApiError(404, {})`, message contains cabin id and `not found` |
| `CAB-UPDATE-03` `updateCabinWithInvalidInputReturns400` | Own cabin | `PUT /api/cabins/{id}` with blank name; separately with `nightlyRate:-5`; separately with non-numeric id `/api/cabins/abc` (valid body) | Each `400`, `ApiError`: `fields.name` / `fields.nightlyRate` / `fields.id`; original cabin unchanged after the two field-error cases |
| `CAB-UPDATE-04` `updateCabinWithNonJsonContentTypeReturns415` | Own cabin | `PUT /api/cabins/{id}` with `Content-Type: text/plain` | `415`, `ApiError(415, {})` |
| `CAB-DELETE-01` `deleteCabinReturns204AndRemovesResource` | Own cabin | `DELETE /api/cabins/{id}` | `204`, empty body; subsequent `GET /api/cabins/{id}` → `404` `ApiError(404, {})`; second `DELETE` → `404` `ApiError(404, {})`; id absent from `GET /api/cabins` |
| `CAB-DELETE-02` `deleteUnknownOrNonNumericCabinReturns400Or404` | No cabin `999999` | `DELETE /api/cabins/999999`; `DELETE /api/cabins/abc` | `404`, `ApiError(404, {})`; `400`, `ApiError(400, {id})` respectively |

### 6.2 Bookings — legacy front-desk CRUD (E6–E10) — `BookingsCrudApiTest`

> Reminder: legacy `POST /api/bookings` and `PUT /api/bookings/{id}` have **no overlap detection and no idempotency**. The suite asserts the documented current behaviour (including that a legacy create succeeds even if dates overlap); overlap/retry guarantees are tested on E12 only. `POST`/`PUT` still validate field rules and cabin existence.

| ID / test method | Given | When | Then |
|---|---|---|---|
| `BKG-LIST-01` `listBookingsReturnsOrderedArrayContainingSeeds` | Clean app | `GET /api/bookings` | `200`, schema `BookingResponse[]`; ids ascending; seed bookings 1 and 2 present with exact fields (cabin 2, 2026-12-20→23, 3 guests, `Test Guest One`, `0000000001`; cabin 1, 2026-12-27→29, 2 guests, `Test Guest Two`, `0000000002`) |
| `BKG-LIST-02` `listBookingsFilteredByCabinReturnsOnlyThatCabin` | Own cabin with one booking; seed cabin 2 has booking 1 | `GET /api/bookings?cabinId={ownCabinId}`; `GET /api/bookings?cabinId=2` | Each `200`, schema `BookingResponse[]`, all elements have `cabinId` equal to the filter, own booking present; unknown filter `?cabinId=987654` → `200` with `[]` |
| `BKG-LIST-03` `listBookingsWithNonNumericCabinFilterReturns400` | — | `GET /api/bookings?cabinId=abc` | `400`, `ApiError(400, {cabinId})` |
| `BKG-GET-01` `getBookingByIdReturnsMatchingBooking` | Own booking created via legacy POST | `GET /api/bookings/{id}` | `200`, schema `BookingResponse`, all fields equal created booking |
| `BKG-GET-02` `getUnknownBookingReturns404ApiError` | No booking `999999` | `GET /api/bookings/999999` | `404`, `ApiError(404, {})`, message contains booking id and `not found` |
| `BKG-GET-03` `getBookingWithNonNumericIdReturns400` | — | `GET /api/bookings/abc` | `400`, `ApiError(400, {id})` |
| `BKG-CREATE-01` `createBookingReturns201LocationAndPersists` | Own cabin; body `cabinId`, `2031-04-01→2031-04-04`, `guests:2`, `guestName:"Kofi Boateng"`, `phone:"+233244000111"` | `POST /api/bookings` | `201`, `Location` path `/api/bookings/{id}` matching body `id`; schema `BookingResponse`; fields echo request; `GET` on Location → `200` identical; `GET /api/bookings?cabinId={id}` contains it |
| `BKG-CREATE-02` `createBookingAppliesNoOverlapOrIdempotencyRules` | Own cabin with one legacy booking | `POST /api/bookings` again with **same cabin and overlapping dates** and different guest, twice | Each returns `201` with a new distinct booking id (2 then 3 bookings for the cabin); documents the legacy contract; restore via cleanup |
| `BKG-CREATE-03` `createBookingWithMissingOrInvalidFieldsReturns400` | Own cabin (sleeps 2) | Parameterized `POST /api/bookings`: `{}` → exact key set `{cabinId, checkIn, checkOut, guests, guestName, phone}` (`guests` is a primitive `int`, so an omitted value is reported as 0); blank `guestName` → `{guestName}`; 101-char `guestName` → `{guestName}`; omitted `guests` or `guests:0` → `{guests}`; `guests:-1` → `{guests}`; `phone:"12345"` and `phone:"0244 000 111"` and `phone:"abcdefg"` → `{phone}`; `guests:5` on a sleeps-2 cabin → `{guests}` (all other fields valid) | `400`, `ApiError(400, expectedFields)` with the stated exact key set, `message` `Invalid request`; no booking created; each field value non-blank |
| `BKG-CREATE-04` `createBookingWithCheckOutNotAfterCheckInReturns400` | Own cabin | `POST /api/bookings` with `checkOut == checkIn`; separately `checkOut` one day before `checkIn` | `400`, `ApiError(400, {checkOut})`, message `Check-out must be after check-in` |
| `BKG-CREATE-05` `createBookingForUnknownCabinReturns404` | No cabin `999999` | `POST /api/bookings` body with `cabinId:999999` and otherwise valid fields | `404`, `ApiError(404, {})`, message contains `Cabin 999999` and `not found`; no booking created |
| `BKG-CREATE-06` `createBookingWithMalformedOrWrongTypedJsonReturns400` | Own cabin | `POST /api/bookings` with `{`; with `guests:"two"`; with `checkIn:"not-a-date"` | `400`, `ApiError` (`fields` `{}` for malformed; `guests`/`checkIn` with `invalid value` for the others) |
| `BKG-CREATE-07` `createBookingWithNonJsonContentTypeReturns415` | Own cabin | `POST /api/bookings` with `Content-Type: text/plain` | `415`, `ApiError(415, {})` |
| `BKG-UPDATE-01` `updateBookingReturns200AndPersists` | Own cabin, own booking via legacy POST | `PUT /api/bookings/{id}` changing dates to `2031-05-01→2031-05-03`, `guests:1`, guest name/phone | `200`, schema `BookingResponse`, `id` and `cabinId` unchanged, all other fields echo the request; `GET` returns same; no `Location` header required |
| `BKG-UPDATE-02` `updateBookingAppliesNoOverlapRule` | Own cabin with two legacy bookings on different dates | `PUT /api/bookings/{secondId}` with dates overlapping the first | `200`, updated body echoes overlapping dates (documents legacy contract) |
| `BKG-UPDATE-03` `updateUnknownBookingOrUnknownCabinReturns404` | Own booking; no cabin `999999` | `PUT /api/bookings/999999` with valid body; separately `PUT /api/bookings/{ownId}` with `cabinId:999999` | Each `404`, `ApiError(404, {})` (message names the missing booking, or the missing cabin for the second) |
| `BKG-UPDATE-04` `updateBookingWithInvalidInputReturns400Or415` | Own booking | `PUT /api/bookings/{id}`: blank `guestName`; `phone:"12"`; `checkOut` equal to `checkIn`; non-numeric id `/api/bookings/abc` with valid body; valid body with `Content-Type: text/plain` | `400` `ApiError` with `{guestName}` / `{phone}` / `{checkOut}` / `{id}` respectively; `415` `ApiError(415, {})` for the last; original booking unchanged |
| `BKG-DELETE-01` `deleteBookingReturns204AndRemovesResource` | Own legacy booking | `DELETE /api/bookings/{id}` | `204`, empty body; `GET /api/bookings/{id}` → `404` `ApiError(404, {})`; second `DELETE` → `404`; id absent from `GET /api/bookings`; history (`GET /api/bookings/{id}/history`) still returns `200` with a `DELETED` event — see §6.4 |
| `BKG-DELETE-02` `deleteUnknownOrNonNumericBookingReturns400Or404` | No booking `999999` | `DELETE /api/bookings/999999`; `DELETE /api/bookings/abc` | `404` `ApiError(404, {})`; `400` `ApiError(400, {id})` |

### 6.3 Retry-safe booking — `POST /api/cabins/{cabinId}/bookings` (E12)

#### 6.3.1 Happy path and date boundaries — `ReliableBookingValidationTest` / `OverlapConflictTest`

| ID / test method | Given | When | Then |
|---|---|---|---|
| `RBOOK-CREATE-01` `reliableBookingCreatesBookingWithLocationAndHistory` | Own cabin (sleeps 3, rate 700.00) and a fresh key `K` | `POST /api/cabins/{cabinId}/bookings` with `Idempotency-Key: K` and canonical body (`2031-03-10→2031-03-13`, 2 guests, `"Ama Mensah"`, `"0244000111"`) | `201`, `Location` path `/api/bookings/{id}` matching body `id`; `Content-Type` JSON; schema `BookingResponse`; fields `cabinId`, dates, guests, name, phone exact; `GET` on Location → `200` same body; `GET /api/bookings?cabinId={id}` contains exactly this one booking; `GET /api/bookings/{id}/history` → one `CREATED` event whose `booking` snapshot equals the created body and whose `priceQuote` has `cabinId`, `from`, `to`, `nights:3`, `total:2100.00`, 3 `nightlyRates` at `700.00` |
| `RBOOK-CREATE-02` `reliableBookingAcceptsUppercaseUuidKey` | Own cabin, fresh key K | `POST` once with the upper-cased form of K; then replay the identical request with K in lower case and capture both responses | First `201`; lowercase replay is treated as the same key: `201` with same `id`, `Location` path and body; one booking total |
| `RBOOK-CREATE-03` `reliableBookingAcceptsStayOfExactly90Nights` | Own cabin | `POST` with `checkIn: 2031-06-01`, `checkOut: 2031-08-30` (exactly 90 nights) | `201`, body echoes dates; `nights` between them is 90 |
| `RBOOK-CREATE-04` `adjacentStaysAreAllowedOnBothSides` | Own cabin with booking `[2031-07-10, 2031-07-13)` | `POST` new key for `[2031-07-13, 2031-07-15)`; another new key for `[2031-07-08, 2031-07-10)` | Both `201`; cabin now has 3 bookings; half-open boundary is not an overlap |
| `RBOOK-CREATE-05` `bookingOnDifferentCabinWithSameDatesIsAllowed` | Cabin A booked `[2031-07-20, 2031-07-23)`; separate cabin B | `POST` to cabin B with new key and identical dates | `201` on cabin B; overlap check is per cabin |

#### 6.3.2 **R1 — Retry safety (exact proof tests)** — `RetrySafetyTest`

> **The test that proves the create action is safe under retry:**
> `RetrySafetyTest#repeatedCreateWithSameIdempotencyKeyReplaysOriginalAndCreatesNoDuplicate` (ID `RBOOK-RETRY-01`).
> **The test that proves an overlapping booking is rejected:**
> `OverlapConflictTest#overlappingBookingIsRejectedWith409AndLeavesOriginalBookingUnchanged` (ID `RBOOK-CONFLICT-01`, §6.3.3).
> Both are `@Severity(BLOCKER)` and named in the Allure report title.

| ID / test method | Given | When | Then |
|---|---|---|---|
| **`RBOOK-RETRY-01`** `repeatedCreateWithSameIdempotencyKeyReplaysOriginalAndCreatesNoDuplicate` | Own cabin C; fresh key K; canonical payload P; count bookings for C before (0) | **Step 1:** POST C with K + P → capture `response1` (`id1`, `Location1`, `body1`). **Step 2:** send the *identical* POST (same path, same K, byte-identical JSON body P) a second time → `response2`. **Step 3:** send it a third time → `response3`. **Then:** `GET /api/bookings?cabinId=C`, `GET /api/bookings/{id1}`, `GET /api/bookings/{id1}/history` | All three responses: `201`; `Location` path equals `/api/bookings/{id1}`; body is schema-valid `BookingResponse` and **deep-equals `body1`** on all contract fields (same `id`, `cabinId`, dates, guests, name, phone); `response2.id == response3.id == id1`; bookings for C: count **1**, containing only `id1`; `GET /api/bookings/{id1}` → `200` `body1`; history for `id1` has **exactly one** event (`CREATED`), i.e. retries append no history; no second booking id exists anywhere in the cabin's list |
| `RBOOK-RETRY-02` `concurrentIdenticalRequestsWithSameKeyCreateOnlyOneBooking` | Own cabin C; fresh key K; payload P | Fire 5 identical POSTs (same K, same P) concurrently with a start latch; repeat the whole scenario 5 times with fresh cabin/key each iteration | Every response is `201` with the **same** booking `id` and same body/Location; each iteration leaves exactly one booking for C and exactly one `CREATED` history event |
| `RBOOK-RETRY-03` `replayWithDifferentKeyCaseIsStillTheSameKey` | Own cabin; key K recorded from a first `201`; `Location`/body captured | Replay identical request using `K` with `.toUpperCase()` (or mixed case) | `201`, same `id`/`Location`/body, one booking total (UUIDs are case-insensitive and normalized) |
| `RBOOK-RETRY-04` `reusingKeyWithDifferentPayloadReturns409AndCreatesNothing` | Own cabin C booked via key K with payload P (`id1`) | For each variant, POST with key K and: (a) same fields but `guests` changed; (b) same fields but `guestName` has one trailing space (`"Ama Mensah "` — fingerprint is raw, no trimming); (c) same fields but `checkIn`/`checkOut` shifted; (d) same payload P but to a **different existing cabin C2** (key reuse across cabins) | Each `409`, Assert `ApiError(409, {})`, message non-blank and contains `Idempotency-Key` (case-insensitive) for (a)–(d) (for d, same key conflict takes precedence); bookings for C remain exactly `[id1]`, C2 remains empty, `id1` body unchanged, history for `id1` still one event |
| `RBOOK-RETRY-05` `failedAttemptDoesNotConsumeIdempotencyKey` | Own cabin C with existing booking B on `[2031-09-01, 2031-09-04)` | (a) POST with fresh key K1 for overlapping `[2031-09-02, 2031-09-05)` → expect `409`; `DELETE /api/bookings/{B}`; retry **same** K1 + same payload → expect `201`. (b) POST with fresh key K2 and valid payload but unknown cabin `999999` → expect `404`; then reuse K2 on a real cabin with the same payload → `201`. (c) POST with fresh key K3 with `checkOut <= checkIn` → `400`; then reuse K3 with corrected dates → `201` | Each failed first attempt returns the stated error with `ApiError` shape and creates **no** booking and **no** history event; each corrected retry with the same key returns `201` with a normal `Location` + body; each key maps to exactly one created booking at the end |
| `RBOOK-RETRY-06` `replayAfterBookingWasDeletedReturns409` | Own cabin C; booking `id1` created with key K; `DELETE /api/bookings/{id1}` → `204` | Replay the identical original POST with key K | `409`, `ApiError(409, {})`, message contains `no longer exists` (case-insensitive); no new booking created for C; `GET /api/bookings/{id1}` still `404` (no ghost `201`); history for `id1` still `200` and ends with `DELETED` |
| `RBOOK-RETRY-07` `replayAfterBookingWasUpdatedReturnsOriginalSnapshot` | Own cabin C; booking `id1` created with key K (payload P); `PUT /api/bookings/{id1}` changes guest name and guests; capture updated booking | Replay the identical original POST with key K + P | `201`, `Location` `/api/bookings/{id1}`, body equals the **original** snapshot (old guest name/guests/dates), not the updated state; still exactly one booking for C and one `CREATED` event; the booking remains in its updated state in the store when fetched with `GET /api/bookings/{id1}` |

#### 6.3.3 **R2 — Overlap detection (exact proof test)** — `OverlapConflictTest`

| ID / test method | Given | When | Then |
|---|---|---|---|
| **`RBOOK-CONFLICT-01`** `overlappingBookingIsRejectedWith409AndLeavesOriginalBookingUnchanged` | Own cabin C; existing booking B created via reliable POST with dates `[2031-10-10, 2031-10-14)`; capture full `BookingResponse` of B, the booking list for C, and B's history | **Phase 1:** for each overlap shape send a reliable create with a **fresh** key and new guest data: (i) identical range `[10-10, 10-14)`; (ii) starts inside `[10-12, 10-16)`; (iii) ends inside `[10-08, 10-12)`; (iv) enclosing `[10-09, 10-15)`; (v) contained one-night `[10-11, 10-12)`; (vi) starts on B's check-in but shorter `[10-10, 10-11)`. **Phase 2:** delete B via `DELETE /api/bookings/{B.id}` (`204`), then replay the exact request from (vi) with its original key. **Phase 3:** send a **non-overlapping** adjacent request `[10-14, 10-16)` with a new key | **Phase 1:** each of (i)–(vi) returns `409`; `Content-Type` JSON; `ApiError(409, {})` with `error: "Conflict"`, non-blank `message` saying the cabin is already booked (contains `Cabin C` and/or `already booked`, case-insensitive), `fields` `{}`; bookings for C remain exactly `[B]` (count 1) and no booking with the new guest data exists; `GET /api/bookings/{B.id}` returns the original booking unchanged; B's history is still exactly one `CREATED` event. **Phase 2:** the replay returns `201` (the failed overlap attempts consumed no key), with a new booking `[10-10, 10-11)`. **Phase 3:** the adjacent request returns `201` and C now has 2 bookings (half-open boundary is not an overlap) |
| `RBOOK-CONFLICT-02` `concurrentDifferentKeysForOverlappingDatesYieldOne201AndOne409` | Own cabin C; two fresh keys K1, K2; same/overlapping payload for `[2031-11-01, 2031-11-04)` | Fire both POSTs concurrently with a start latch; repeat 5 iterations with fresh cabin/keys/dates | Exactly one response `201` and one `409`; the `201` body is a valid booking, the `409` body is `ApiError(409, {})`; exactly one booking exists for C with the winning id; history has exactly one `CREATED` event; the loser's key can later be used for a non-overlapping request (not consumed) |
| `RBOOK-CONFLICT-03` `overlapIsRejectedEvenWhenBlockingBookingCameFromLegacyEndpoint` | Own cabin C with overlapping booking created via legacy `POST /api/bookings` `[2031-12-01, 2031-12-04)` | Reliable POST to C with new key for `[2031-12-03, 2031-12-06)` | `409`, `ApiError(409, {})`; no new booking; overlap check sees all bookings for the cabin regardless of creation route |
| `RBOOK-CONFLICT-04` `overlapBlocksAcrossDifferentGuestCountsAndNames` | Own cabin C with booking `[2032-01-05, 2032-01-08)` | Reliable POST to C with new key, different guest name/phone/guests, dates `[2032-01-07, 2032-01-09)` | `409`, `ApiError(409, {})`; no second booking; conflict depends only on cabin + dates |

#### 6.3.4 Validation, bad input, and not found — `ReliableBookingValidationTest`

All cases: no booking is created for the target cabin, and (where a fresh key is supplied) no idempotency record is stored — verified by the retry-success check in `RBOOK-RETRY-05` and by checking the cabin's booking list is unchanged.

| ID / test method | Given | When | Then |
|---|---|---|---|
| `RBOOK-VAL-01` `missingIdempotencyKeyReturns400` | Own cabin; valid body | POST **without** `Idempotency-Key` header | `400`, `ApiError(400, {Idempotency-Key})`, message `Invalid request`; `fields["Idempotency-Key"]` non-blank (and names `Idempotency-Key`); no booking |
| `RBOOK-VAL-02` `blankIdempotencyKeyReturns400` | Own cabin; valid body | POST with header `Idempotency-Key: ""` and separately `"   "` (whitespace) | `400`, `ApiError(400, {Idempotency-Key})`, message `Invalid request`; no booking. If a whitespace header is stripped to absent by the HTTP client, still assert the same 400 + `Idempotency-Key` key |
| `RBOOK-VAL-03` `nonUuidIdempotencyKeyReturns400` | Own cabin; valid body | POST with each: `abc`; `123e4567-e89b-12d3-a456-42661417400` (35 chars); `123e4567e89b12d3a456426614174000` (no hyphens); `{123e4567-e89b-12d3-a456-426614174000}`; `g23e4567-e89b-12d3-a456-426614174000` (non-hex); valid UUID + `-extra`; 37-char string | Each `400`, `ApiError(400, {Idempotency-Key})`, message `Invalid request`, field value mentions a valid UUID; no booking |
| `RBOOK-VAL-04` `missingRequiredBodyFieldsReturns400` | Own cabin; valid key | POST bodies: `{}`; each single-field removal from the canonical payload (remove `checkIn`; remove `checkOut`; remove `guests`; remove `guestName`; remove `phone`) | Each `400`, `ApiError(400, expectedField)` with `message: "Invalid request"`; for `{}` assert the exact key set `{checkIn, checkOut, guests, guestName, phone}`; for single removals assert the removed field key is present; no booking |
| `RBOOK-VAL-05` `checkOutNotAfterCheckInReturns400` | Own cabin; valid key | POST `checkOut == checkIn`; POST `checkOut` one day before `checkIn`; POST `checkOut` 30 days before `checkIn` | Each `400`, `ApiError(400, {checkOut})`, `fields.checkOut` non-blank (e.g. `must be after check-in`); no booking |
| `RBOOK-VAL-06` `stayLongerThan90NightsReturns400` | Own cabin; valid key | POST `checkIn: 2032-02-01`, `checkOut`: 91 nights later (`2032-05-02`) | `400`, `ApiError(400, {checkOut})`, `fields.checkOut` mentions `90` and `nights`; no booking. (Exactly 90 nights is covered by `RBOOK-CREATE-03` → `201`.) |
| `RBOOK-VAL-07` `guestsOutsideRangeOrOverCapacityReturns400` | Own cabin with `sleeps:2`; valid key | POST `guests:3` (over capacity); `guests:0`; `guests:-1` | `400`, `ApiError(400, {guests})`; for `guests:3` field value mentions capacity/`2` (e.g. `must not exceed 2`); no booking |
| `RBOOK-VAL-08` `invalidGuestNameReturns400` | Own cabin; valid key | POST `guestName:""`; `guestName:"   "`; `guestName` of 101 characters | Each `400`, `ApiError(400, {guestName})`; no booking |
| `RBOOK-VAL-09` `invalidPhoneReturns400` | Own cabin; valid key | POST `phone` each: `"123456"` (6 digits); `"1234567890123456"` (16 digits); `"0244 000 111"` (spaces); `"0244-000-111"`; `"abcdefgh"`; `"+123456"` (6 digits after +); `""` | Each `400`, `ApiError(400, {phone})`, field value non-blank (mentions 7 to 15 digits); no booking. (Valid forms with 7 digits, 15 digits, and leading `+` are covered positively in `RBOOK-CREATE-01` / a small positive parameterized test.) |
| `RBOOK-VAL-10` `malformedOrWrongTypedJsonReturns400` | Own cabin; valid key | POST body `{` ; POST `guests:"two"`; POST `guests:2.5`; POST `checkIn:"10-03-2031"` (not ISO `yyyy-MM-dd`); POST `checkOut:"2031-02-30"` (impossible date) | Each `400`, `ApiError(400, expectedFields)`, `message: "Invalid request"`; malformed body → `fields {}`; wrong-type/format cases → `fields` contains `guests` / `checkIn` / `checkOut` with `invalid value`; no booking |
| `RBOOK-VAL-11` `unknownCabinReturns404` | No cabin `999999`; valid key; valid body | POST `/api/cabins/999999/bookings` | `404`, `ApiError(404, {})`, message contains `Cabin 999999` and `not found`; no booking |
| `RBOOK-VAL-12` `nonNumericCabinIdReturns400` | Valid key; valid body | POST `/api/cabins/abc/bookings` | `400`, `ApiError(400, {cabinId})`, message `Invalid request` |
| `RBOOK-VAL-13` `nonJsonContentTypeReturns415` | Own cabin; valid key | POST valid JSON text with `Content-Type: text/plain` (and separately no `Content-Type`) | `415`, `ApiError(415, {})`, message `Unsupported media type` |
| `RBOOK-VAL-14` `notAcceptableReturns406` | Own cabin; valid key; valid body | POST with `Accept: application/xml` | `406`, `ApiError(406, {})`, message `Not acceptable`; no booking |
| `RBOOK-VAL-15` `futureDatesAllowedButBoundaryCompleted` | Own cabin; valid key | POST for dates far in the future (e.g. 2035) and, separately, dates in the past (allowed by contract) — two different cabins/keys | Both `201`; no past-date rejection is asserted because the contract explicitly allows backfill |

### 6.4 Booking history (E11) — `BookingHistoryApiTest`

| ID / test method | Given | When | Then |
|---|---|---|---|
| `HIST-01` `reliableCreateRecordsOneCreatedEventWithPriceSnapshot` | Own cabin (rate 700.00, sleeps 3) booked via reliable POST for 3 nights | `GET /api/bookings/{id}/history` | `200`, array schema `BookingHistoryResponse[]`; length 1; event: `eventId > 0`, `bookingId == id`, `type == "CREATED"`, `occurredAt` valid ISO-8601 date-time, `booking` equals created `BookingResponse`, `priceQuote` non-null with `cabinId`, `from`, `to`, `nights:3`, `total:2100.00`, 3 `nightlyRates` with consecutive dates and rate `700.00` |
| `HIST-02` `idempotentReplayAddsNoHistoryEvent` | Booking created with key K; history length 1 | POST identical request with K again (`201` replay); `GET history` | Still exactly 1 event, identical `eventId` and `occurredAt` |
| `HIST-03` `historyRecordsCreatedUpdatedDeletedAndSurvivesDelete` | Own cabin; booking created via reliable POST (event 1) | `PUT /api/bookings/{id}` with changed guest name/dates (event 2); `DELETE /api/bookings/{id}` (`204`); then `GET /api/bookings/{id}/history` | `200`; array length 3; types in order `CREATED`, `UPDATED`, `DELETED`; `eventId` strictly increasing; `bookingId == id` for all; `booking` snapshots show original → updated → updated (delete snapshot); `occurredAt` non-decreasing and valid; `GET /api/bookings/{id}` → `404` (history survives hard delete) |
| `HIST-04` `legacyBookingLifecycleAppendsEvents` | Own cabin; booking created via legacy `POST /api/bookings` | Read history; update via legacy PUT; read history; delete via legacy DELETE; read history | After create: one `CREATED`; after update: `CREATED`, `UPDATED`; after delete: `CREATED`, `UPDATED`, `DELETED`; schema valid each time |
| `HIST-05` `overlimitLegacyStayRecordsNullPriceQuote` | Own cabin; legacy booking with a stay longer than 90 nights (legacy endpoint does not enforce the limit) | `GET /api/bookings/{id}/history` | `200`; the `CREATED` event has `priceQuote` present and `null` (per contract) |
| `HIST-06` `unknownBookingIdReturns404` | No booking `999999` and no history | `GET /api/bookings/999999/history` | `404`, `ApiError(404, {})`, message non-blank (e.g. `Booking 999999 not found`) |
| `HIST-07` `nonNumericIdReturns400` | — | `GET /api/bookings/abc/history` | `400`, `ApiError(400, {id})`, message `Invalid request` |

### 6.5 Price quote (E13) — `QuoteApiTest`

| ID / test method | Given | When | Then |
|---|---|---|---|
| `QUOTE-01` `quoteReturnsFlatRateBreakdownWithoutCreatingBooking` | Seed cabin 3 (rate 1200.00); count bookings for cabin 3 before (at least seed none; capture exact) | `GET /api/cabins/3/quote?from=2027-01-08&to=2027-01-11` | `200`, schema `PriceQuoteResponse`; `cabinId:3`, `from:"2027-01-08"`, `to:"2027-01-11"`, `nights:3`, `total:3600.00`, `nightlyRates` length 3: `2027-01-08/1200.00`, `2027-01-09/1200.00`, `2027-01-10/1200.00`; booking list for cabin 3 unchanged; history not created |
| `QUOTE-02` `quoteUsesCabinSpecificRate` | Seed cabin 1 (rate 650.00) | `GET /api/cabins/1/quote?from=2031-02-01&to=2031-02-04` | `200`; `nights:3`, `total:1950.00`, each nightly rate `650.00` |
| `QUOTE-03` `quoteAcceptsExactly90Nights` | Seed cabin 2 | `GET /api/cabins/2/quote?from=2031-01-01&to=2031-04-01` (90 nights) | `200`; `nights:90`, `nightlyRates` length 90, `total` = `900.00 × 90 = 81000.00` |
| `QUOTE-04` `quoteUnknownCabinReturns404` | No cabin `999999` | `GET /api/cabins/999999/quote?from=2031-01-01&to=2031-01-03` | `404`, `ApiError(404, {})`, message contains `Cabin 999999` and `not found` |
| `QUOTE-05` `quoteMissingOrMalformedDatesReturns400` | Seed cabin 3 | `GET quote` with: no query params; only `from`; only `to`; `from=not-a-date&to=2031-01-03`; `from=2031-01-01&to=not-a-date` | Each `400`, `ApiError(400, expectedFields)` with keys `from`/`to`/both as applicable; `message: "Invalid request"`; values non-blank |
| `QUOTE-06` `quoteWithToNotAfterFromReturns400` | Seed cabin 3 | `from=2031-01-05&to=2031-01-05`; `from=2031-01-05&to=2031-01-04` | Each `400`, `ApiError(400, {to})`, field value non-blank (e.g. `must be after from`) |
| `QUOTE-07` `quoteRangeLongerThan90NightsReturns400` | Seed cabin 3 | `from=2031-01-01&to=2031-04-02` (91 nights) | `400`, `ApiError(400, {to})`, field mentions `90` and `nights` |
| `QUOTE-08` `quoteNonNumericCabinIdReturns400` | — | `GET /api/cabins/abc/quote?from=2031-01-01&to=2031-01-03` | `400`, `ApiError(400, {cabinId})` |

### 6.6 Framework and cross-cutting contract checks — `FrameworkContractTest`

| ID / test method | Given | When | Then |
|---|---|---|---|
| `FW-404-01` `unknownRouteReturns404ApiError` | — | `GET /api/does-not-exist` | `404`, `ApiError(404, {})`, message `Resource not found` |
| `FW-405-01` `wrongMethodReturns405ApiErrorWithAllowHeader` | Seed cabin 1 exists | `PATCH /api/cabins/1`; `DELETE /api/cabins`; `PUT /api/bookings` (no id); `GET /api/cabins/1/bookings`; `DELETE /api/bookings/1/history` | Each `405`, `ApiError(405, {})`, message `Method not allowed`; `Allow` header present and contains the method(s) supported by that path (e.g. `GET, PUT, DELETE` for `/api/cabins/1`; `GET, POST` for `/api/cabins`); `DELETE /api/bookings/1/history` does not delete history |
| `FW-406-01` `unacceptableAcceptHeaderReturns406ApiError` | Seed cabin 1 | `GET /api/cabins/1` with `Accept: application/xml`; `GET /api/cabins/1/history` with `Accept: text/plain` | Each `406`, `ApiError(406, {})`, message `Not acceptable` |
| `FW-415-01` `nonJsonBodyOnBodyEndpointsReturns415ApiError` | Own cabin | `POST /api/cabins`, `PUT /api/cabins/{id}`, `POST /api/bookings`, `PUT /api/bookings/{ownBookingId}`, `POST /api/cabins/{cabinId}/bookings` (with valid key) each with `Content-Type: text/plain` | Each `415`, `ApiError(415, {})`, message `Unsupported media type` |
| `FW-400-01` `nonNumericIdParametersReturn400AcrossResources` | — | `GET /api/cabins/abc`; `GET /api/cabins/abc/quote?...`; `GET /api/bookings/abc`; `GET /api/bookings/abc/history`; `GET /api/bookings?cabinId=abc` | Each `400`, `ApiError(400, {id})` or `{cabinId}` per path/query parameter; `message: "Invalid request"` |
| `FW-AUDIT-01` `sharedErrorAssertionsHoldForEveryErrorResponse` | Helper used by every error test | (cross-cutting, not standalone) | Every error body goes through one `assertApiError(...)` helper enforcing §5.4 step 6, guaranteeing no error path can drift to a different envelope |

---

## 7. Response validation checklist (definition of "asserted")

For each test case marked as happy path, the minimum assertions before it can pass are:

- [ ] Expected HTTP status.
- [ ] `Content-Type: application/json` (or empty body on `204`).
- [ ] For `201`: `Location` header present, path matches `/{collection}/{id}` with `id` equal to body `id`, and a follow-up `GET` resolves it (except replay-after-delete cases).
- [ ] For `405`: `Allow` header present and correct.
- [ ] Body validated against the OpenAPI component schema (types, formats, enums, nested objects/arrays).
- [ ] Every contract field listed in §6 asserted for its expected value (exact for deterministic values; relative/derived for ids, dates, timestamps, totals).
- [ ] Side effects verified on the API when relevant (persistence via follow-up `GET`, listing, history, or unchanged-before/after counts).
- [ ] For errors: full `ApiError` shape, `fields` key set, and message semantics as in §5.4 step 6.

---

## 8. Reporting (Allure)

- **Generation:** `allure-junit5` writes raw results to `target/allure-results` during `mvn test`. `allure-maven` (or the Allure CLI in the Docker/CI step) generates the HTML report to `target/allure-report`, with `allure-report` bundled into the container output or produced in a separate report step. `allure-rest-assured` attaches requests/responses; `@Step` annotations cover multi-call scenarios (e.g. retry steps 1–3); `@Severity` and `@Description` give business context.
- **Behaviour on failure:** test failures still write Allure results; the CI workflow always generates the report and uploads it **even when tests fail** (`if: always()`), so the manager can see exactly which case failed and the full request/response.
- **Categories:** `categories.json` distinguishes product defects (assertions on API behaviour: status/body/contract) from test defects (setup/teardown/unexpected exceptions) so a broken test environment is not misread as an API bug.
- **Environment info:** `environment.properties` (written at run start) lists `BASE_URI`, application commit/version, suite version, max-stay-nights assumption, and run timestamp. `executor.json` links the report to the CI run.
- **Readability requirements:** every test has a human-readable display name, a feature/story grouping matching §6, and a description stating the contract rule it protects. The two BLOCKER tests (`RBOOK-RETRY-01`, `RBOOK-CONFLICT-01`) are called out in the report's feature names ("Retry safety — proof", "Overlap conflict — proof").
- **Artifacts:** a committed sample report lives under `docs/allure-report/` (open `index.html` with an Allure report server or any static file server); CI additionally uploads `allure-results` (raw, for history) and `allure-report` (HTML) as build artifacts retained for at least 30 days.

---

## 9. CI/CD pipeline

### 9.1 Dockerfile (test runner)

- **Build stage:** `maven:3.9-eclipse-temurin-21` — resolves dependencies (`mvn -B -q dependency:go-offline`), compiles tests.
- **Runtime stage:** JDK 21 + Maven image (needed to execute the suite) with a non-root user, the test project copied in, and an entrypoint script that runs `mvn -B test` (optionally passing `-DBASE_URI=$BASE_URI`), then optionally generates the Allure report if the `allure` CLI is installed.
- **Configuration:** `BASE_URI` env var (default `http://localhost:8080`), `MAVEN_OPTS`, and optional `SUITE_TAGS`. The container does **not** bundle the application under test; it targets the running app. `.dockerignore` excludes `target/`, `.git/`, and IDE files so builds are reproducible and fast.
- **Exit code:** the container exits non-zero when any test fails, so Docker/CI fails loudly.
- **Reliability details:** pin the base image tag (not `latest`), use `mvn -B` (no download progress noise), and cache `~/.m2` in CI via `actions/cache` keyed on `pom.xml` hash.

### 9.2 GitHub Actions workflow (`.github/workflows/api-tests.yml`)

**Triggers:** `push` (all branches), `pull_request`, and `workflow_dispatch`. Optionally a nightly `schedule` run to catch drift in a shared environment.

**Jobs/steps (single job `api-tests` on `ubuntu-latest`):**

1. **Checkout** the test repository (and the application repository at the commit under test — as a sibling checkout or git submodule/pinned ref, never editing its files).
2. **Set up JDK 21** (`actions/setup-java`, Temurin, Maven cache).
3. **Build the application** from its own repo (`mvn -B -DskipTests package` or run via its own documented `mvn spring-boot:run`) and **start it in the background** on port 8080. Do not run the application's unit tests as a substitute for API tests; they may run as an earlier unrelated job.
4. **Wait for the API** to be ready: loop `curl -fsS http://localhost:8080/api/cabins` up to 60 s; fail early with the application log if it never becomes ready.
5. **Build the test-runner image:** `docker build -t kakum-api-tests .`
6. **Run the suite in Docker:** `docker run --rm --network host -e BASE_URI=http://localhost:8080 -v "${{ github.workspace }}/target/allure-results:/work/target/allure-results" kakum-api-tests` (or copy results out via a mounted directory). This step fails on any failed test → the job fails → branch protection blocks merge / release.
7. **Always (even on failure): generate the Allure report** (`allure generate target/allure-results -o target/allure-report --clean`, using `simple-http-server` not required) and **upload artifacts** with `actions/upload-artifact@v4`: `allure-report` (HTML) and `allure-results` (raw), `if-no-files-found: error`, retention 30 days.
8. **Stop the API** (`if: always()`), and capture its logs as an artifact on failure for triage.
9. **Optional:** publish the report to GitHub Pages / a `gh-pages` branch or Allure TestOps for a durable link; keep Allure history between runs via a cache keyed on the workflow/branch.

**Failure semantics:** a failed test makes step 6 exit non-zero; steps 7–8 still run because of `if: always()`; the job's final conclusion remains **failure**. A compile error, Docker build error, or app-start failure also fails the job (no silent green pipeline). No `continue-on-error` on the test step.

### 9.3 Postman in the workflow?

Postman/Newman is **not** the gate. The collection lives in the repo and may optionally be run as a smoke job against a deployed environment, but CI pass/fail is defined solely by the REST Assured suite and the Allure artifacts.

---

## 10. Execution plan and commit sequencing

Meaningful incremental history (each commit builds on the last, each leaves the repo coherent):

1. `docs: add API test plan and strategy` — this plan, scope, risk focus.
2. `chore: scaffold Maven REST Assured project with pinned dependencies` — `pom.xml`, layout, `BaseApiTest`, contract schema extraction/resources, a first smoke test (`CAB-LIST-01`).
3. `test: cover cabin CRUD endpoints` — E1–E5 happy and error paths.
4. `test: cover legacy booking CRUD and history endpoints` — E6–E11.
5. `test: prove retry-safe booking creation and idempotent replay` — E12 happy path + `RetrySafetyTest` (R1).
6. `test: prove overlapping bookings are rejected with 409` — `OverlapConflictTest` (R2).
7. `test: cover reliable booking validation and framework error shape` — remaining E12 negatives, E14.
8. `test: cover quote endpoint` — E13.
9. `feat: add Allure reporting and categories` — annotations, filters, report generation.
10. `chore: add Postman collection and environment for exploration`.
11. `ci: containerise suite and add GitHub Actions pipeline` — Dockerfile, workflow, README run instructions.
12. `docs: add sample Allure report and test rationale note`.

---

## 11. Entry / exit criteria and defect handling

### Entry criteria

- Application builds and starts on the target commit; `GET /api/cabins` returns `200`; `openapi.json` at that commit matches the pinned contract copy (a drift check diffs the live `/v3/api-docs` against the pinned copy and reports drift as a test failure or a separate non-silent warning — the suite must know which contract it is validating).
- Maven project compiles cleanly with pinned dependencies (`mvn -B test-compile`).
- Fresh state available for the run (new app process in CI; fresh or self-isolated tests locally).

### Exit criteria (release gate)

- 100% of cases in §6 executed; 0 failed, 0 skipped (parameterized cases count individually). Any skipped case must be justified in the report, not silently excluded.
- Specifically: `RBOOK-RETRY-01` (and `RBOOK-RETRY-02`), `RBOOK-CONFLICT-01` (and `RBOOK-CONFLICT-02`) pass — the retry-safety and overlap guarantees are non-negotiable blockers.
- Allure report generated and attached as a CI artifact, showing the BLOCKER tests and any failure detail.
- Contract-drift check passes or is explicitly resolved (the pinned contract updated in the same change that updates the API contract, with the test suite reviewed for intentional vs accidental changes).

### Defect handling

- A failing test is a reported finding with the test id, request, expected vs actual, and the Allure attachment. **Never** weaken an assertion or edit the application to make a test pass; if the contract intentionally changed, update the contract snapshot and the affected tests in a reviewed commit with rationale.
- Severity mapping: `BLOCKER` — retry duplicate, overlap accepted, data loss/corruption, daily happy path broken; `CRITICAL` — contract status/header/error-shape regression, validation gap; `NORMAL` — message wording, edge boundary; `MINOR` — cosmetic/message-only differences where the shape and fields are correct.
- Flaky concurrency tests are investigated: repeat with more iterations to distinguish a real race (product defect) from test-harness issues; concurrency test failures are never ignored.

---

## 12. Traceability matrix (rubric → plan)

| Deliverable | Where in this plan |
|---|---|
| Endpoints and methods in scope | §2.1 (E1–E14), §6 |
| Tools used (Postman, REST Assured) and why | §3, §4.3 |
| Exact test proving retry safety | §6.3.2, **`RBOOK-RETRY-01`** `RetrySafetyTest#repeatedCreateWithSameIdempotencyKeyReplaysOriginalAndCreatesNoDuplicate` (plus concurrent `RBOOK-RETRY-02`) |
| Exact test proving overlap rejection | §6.3.3, **`RBOOK-CONFLICT-01`** `OverlapConflictTest#overlappingBookingIsRejectedWith409AndLeavesOriginalBookingUnchanged` (plus concurrent `RBOOK-CONFLICT-02`) |
| Happy path + error paths per endpoint (invalid input, unknown cabin/booking, overlap, duplicate create) | §6.1–§6.6 |
| Status, headers (`Location`, `Allow`, `Content-Type`), full body vs OpenAPI | §5.4, §7 |
| Additive-field tolerance (seasonal pricing) | §2.2, §5.4 steps 4–7, R5 |
| Maven setup, pinned dependencies, structure | §3, §5.1 |
| Dockerfile and GitHub Actions (every push, fail on test failure, artifacts) | §9.1–§9.2 |
| Allure report (pass/fail, failure detail, artifact) | §8 |
| Test independence and executable detail | §4.2, §5.3, §5.5, §6 |
