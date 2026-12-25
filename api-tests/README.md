# Kakum Lodge API — REST Assured test project

Black-box API tests for the Kakum Lodge Cabins & Bookings API. This Maven project
talks to a **running** instance over HTTP only; it never imports or starts the
application and does not modify the application source, configuration, or root
`pom.xml`.

- **Framework:** REST Assured 6.0.1 + JUnit Jupiter 5.14.5 + AssertJ 3.27.7
- **Contract validation:** JSON Schema generated from the pinned `openapi.json`
- **Reporting:** Allure (`allure-junit5`, `allure-rest-assured`, `allure-maven`)
- **Java target:** 21 (`maven.compiler.release`), Maven 3.9+
- **Dependencies and plugin versions:** all pinned explicitly in `api-tests/pom.xml`

## Run the suite

Start the API first, for example from the repository root:

```bash
mvn spring-boot:run                               # http://localhost:8080
# or on another port:
java -jar target/cabins-api-1.0.0.jar --server.port=9090
```

Then, in `api-tests/`:

```bash
# default target http://localhost:8080
mvn test

# point at another running instance (env var beats -DbaseUri beats default)
BASE_URI=http://localhost:9090 mvn test
# PowerShell: $env:BASE_URI='http://localhost:9090'; mvn test
```

Target resolution order in `BaseApiTest`: `BASE_URI` environment variable →
`baseUri` system property (`-DbaseUri=...`) → `http://localhost:8080`.

Run a subset:

```bash
mvn "-Dtest=RetrySafetyTest,OverlapConflictTest" test
```

Generate the Allure HTML report (raw results are written to
`target/allure-results` during `mvn test`):

```bash
mvn allure:report        # writes target/allure-report/index.html
mvn allure:serve         # opens the report in a temporary local server
```

> Allure publishes `2.35.1` as the newest 2.35.x commandline bundle even though the
> Java adapters are `2.35.6`; `allure-maven` is pinned to render with CLI `2.35.1`
> (cached in `.allure/`, ignored by Git). The CI workflow and Docker image use the
> same pinned report version.

## What is covered

| Test class | Focus |
| --- | --- |
| `CabinsApiTest` | `GET /api/cabins`, `GET /api/cabins/{id}`, `POST /api/cabins`, `PUT /api/cabins/{id}`, `DELETE /api/cabins/{id}`: happy paths, `Location`, persistence, validation, 400/404/415 errors |
| `BookingsCrudApiTest` | Legacy front-desk booking CRUD: list/filter/get/create/update/delete, `Location`, validation errors, history survival after delete, and the documented no-overlap/no-idempotency limitation of legacy POST/PUT |
| `ReliableBookingValidationTest` | Retry-safe `POST /api/cabins/{cabinId}/bookings`: 201 + `Location` + history snapshot, 90-night boundary, half-open adjacency, validation and `Idempotency-Key` rules (400/404/415) |
| `RetrySafetyTest` | **R1 proof:** identical retries replay the original 201 with one booking and one history event; concurrent identical retries; key case normalisation; 409 on key reuse with a different request; failed attempts do not consume keys; replay after delete (409) and after update (original snapshot) |
| `OverlapConflictTest` | **R2 proof:** every overlap shape returns 409 with the `ApiError` envelope and no side effects; concurrent different keys yield one 201 and one 409; overlap is scoped to a cabin; legacy-created bookings block reliable creates |
| `BookingHistoryApiTest` | `GET /api/bookings/{id}/history`: CREATED/UPDATED/DELETED order, snapshots, immutable price quotes, null `priceQuote` for over-limit legacy stays, 404/400 |
| `QuoteApiTest` | `GET /api/cabins/{cabinId}/quote`: rate breakdown, 90-night boundary, month-crossing dates, pure read with no booking side effect, 400/404 validation |
| `FrameworkContractTest` | Unknown route 404, 405 with exact `Allow` header parsing, 415 unsupported media type across all body endpoints, non-numeric path/query ids, and the disabled `@Disabled` contract test for the known 406 gap |

Verified locally against the running application (both via Maven and via the
Docker test runner): **150 tests, 0 failures, 0 errors, 1 skipped** (the skipped
test is the tracked 406 contract gap below).

## Docker and CI

The repository-root `Dockerfile` builds a test-runner image (it does **not**
bundle the application; point `BASE_URI` at a running instance):

```bash
# from the repository root
docker build -t kakum-lodge-api-tests .

# Linux / CI (app runs on the host at localhost:8080)
mkdir -p api-tests/target/allure-results
chmod 0777 api-tests/target/allure-results   # container runs as UID 1000
docker run --rm --network host \
  -e BASE_URI=http://localhost:8080 \
  -v "$PWD/api-tests/target/allure-results:/work/target/allure-results" \
  kakum-lodge-api-tests

# Docker Desktop (Windows/macOS) against a host app on port 9090
docker run --rm \
  -e BASE_URI=http://host.docker.internal:9090 \
  --add-host=host.docker.internal:host-gateway \
  -v "${PWD}/api-tests/target/allure-results:/work/target/allure-results" \
  kakum-lodge-api-tests
```

The image runs as non-root `ubuntu` (UID 1000) and executes `mvn -B -o test`
offline with dependencies pre-resolved in the build stage. It exits non-zero on
any test failure and writes raw Allure results to `/work/target/allure-results`;
when bind-mounting that directory on Linux, make sure it is writable by UID 1000
(the CI workflow runs `chmod 0777` on it, because the GitHub Actions runner is
UID 1001).

`.github/workflows/api-tests.yml` runs on `push`, `pull_request`, and
`workflow_dispatch`: it builds the application (`mvn -B -DskipTests package`),
starts `target/cabins-api-1.0.0.jar`, waits up to 60 s for `GET /api/cabins` to
return `200`, builds the runner image, runs it with `--network host` and
`BASE_URI=http://localhost:8080`, generates the Allure report even when tests
fail, and uploads `allure-report`, raw `allure-results`, and the application log
on failure (retained 30 days). A failed test fails the job.

On successful `main` runs, a follow-up `deploy-allure` job publishes the Allure
report to GitHub Pages once **Settings → Pages → Source** is set to **GitHub
Actions**: <https://selom-kwame-amuzu.github.io/Testing-A-Working-API-Kakum-Lodge/>.
If Pages is not enabled yet, that job warns and skips deployment without failing
the workflow; enable Pages and re-run the workflow to publish.

## Sample report and strategy links

- Allure report: generate it locally with `mvn allure:report` and open
  `target/allure-report/index.html`; CI uploads the same report as the
  `allure-report` artifact. Generated reports are not committed. Recorded sample
  summary: [`../docs/allure-summary.json`](../docs/allure-summary.json) (150 total,
  149 passed, 1 skipped — the skip is the intentional `@Disabled` `FW-406-01` test
  tracking `DEF-01`, not an ignored failure; from a local run against
  `http://localhost:9090` because port 8080 was occupied — CI targets port 8080).
- Strategy and rationale note: [`../docs/TEST_STRATEGY.md`](../docs/TEST_STRATEGY.md).
- Test plan and traceability: [`../TEST_PLAN.md`](../TEST_PLAN.md) (as-built v1.1).
- Companion Postman collection: [`../postman/README.md`](../postman/README.md).

## Design choices

- **Independent tests.** Every mutating test creates its own cabin (unique name,
  tracked for cleanup in `@AfterEach`; bookings are deleted before the cabin
  because cabin delete does not cascade). Dates are in 2030+ so tests do not
  depend on seed bookings or on each other.
- **Two-layer contract checks.** Responses are validated against generated JSON
  Schemas (`src/test/resources/schemas/`) and then asserted field-by-field on
  contract values. `additionalProperties` is allowed and no test asserts exact key
  sets or raw JSON strings, so additive fields (for example seasonal pricing) do
  not break unrelated tests.
- **Relevant headers and errors.** Every error asserts the full `ApiError`
  envelope (`timestamp` fresh ISO-8601 instant, `status`, `error`, `message`,
  `fields` map of non-blank strings). `Location` is validated host/port-independently;
  405 `Allow` is split on commas and trimmed; JSON responses check `Content-Type`.
- **Schema pipeline.** `tools/generate_schemas.py` reads the root `openapi.json`,
  copies it to `src/test/resources/contract/openapi.json` and writes the component
  schemas to `src/test/resources/schemas/` (local component `$ref`s inlined; list
  wrappers `$ref` `CabinResponse`, `BookingResponse`, or `BookingHistoryResponse`
  so they cannot drift). The generator also restores constraints omitted by
  springdoc (`required` arrays for response/error contracts, `minLength: 1` for
  `@NotBlank` fields) and references `booking.max-stay-nights` instead of
  duplicating the configurable stay limit. Re-run after updating the contract:
  `python api-tests/tools/generate_schemas.py` from the repository root.
- **Failure evidence.** `AllureRestAssured` attaches request/response details and
  `RestAssured.enableLoggingOfRequestAndResponseIfValidationFails()` logs failing
  exchanges; tests are annotated with Allure `@Epic/@Feature/@Story/@Severity/@Description`.

## Known contract gap (406 Not Acceptable)

`openapi.json` documents `406` as an `ApiError` JSON body. The live API currently
returns `406` with `Content-Length: 0` and no `Content-Type`; for reliable-create
it can even create the booking before negotiating the response media type. Rather
than weakening assertions or editing the application, the contract expectation is
kept in `FrameworkContractTest.unsupportedAcceptHeaderShouldReturn406ApiError()`
with a `@Disabled` reason. The companion Postman collection records the current
behaviour in request `FW-10` (see `postman/README.md`).

Other observed behaviours encoded as the current contract (not app bugs to fix in
tests): missing primitive fields fail Jackson binding before Bean Validation and
report `fields.<name> = "invalid value"`; legacy `POST/PUT /api/bookings` do not
enforce overlap, capacity, or idempotency; legacy stays over 90 nights are
accepted and record `priceQuote: null` in history; `POST /api/cabins` `{}` reports
only `fields.sleeps`; the front-desk update of a reliable booking appends
`UPDATED` history while replay returns the stored original snapshot.

## Postman companion

The exploratory collection and environment live in `postman/` at the repository
root:

```bash
npx --yes newman@6.2.1 run \
  postman/Kakum-Lodge-Bookings.postman_collection.json \
  -e postman/Kakum-Lodge.local.postman_environment.json
```

See `postman/README.md` for the run order, variables, and known-gap notes. See
`TEST_PLAN.md` at the repository root for the full test strategy and risk matrix.
