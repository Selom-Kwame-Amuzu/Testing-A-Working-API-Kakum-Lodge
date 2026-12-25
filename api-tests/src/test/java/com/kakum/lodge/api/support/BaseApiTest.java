package com.kakum.lodge.api.support;

import io.qameta.allure.restassured.AllureRestAssured;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Shared setup for every API test class.
 *
 * <p>Target application: {@code BASE_URI} environment variable, else the
 * {@code baseUri} system property, else {@code http://localhost:8080}. Tests
 * never start or import the application; they talk to a running instance over
 * HTTP only.</p>
 *
 * <p>Isolation: every test that mutates state creates its own cabin (tracked
 * here for cleanup) and uses dates in 2030+, so tests do not depend on each
 * other or on execution order. After each test the created cabins' bookings
 * are deleted first, then the cabins, because deleting a cabin does not delete
 * its bookings.</p>
 */
public abstract class BaseApiTest {

    protected static String baseUrl;

    private final List<Long> createdCabins = new ArrayList<>();

    @BeforeAll
    static void configureRestAssured() {
        String env = System.getenv("BASE_URI");
        String property = System.getProperty("baseUri");
        if (env != null && !env.isBlank()) {
            baseUrl = env.trim();
        } else if (property != null && !property.isBlank()) {
            baseUrl = property.trim();
        } else {
            baseUrl = "http://localhost:8080";
        }
        RestAssured.baseURI = baseUrl;
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
        RestAssured.filters(new AllureRestAssured());
    }

    @BeforeEach
    void writeAllureEnvironment() {
        Path resultsDir = Path.of(System.getProperty("allure.results.directory", "target/allure-results"));
        try {
            Files.createDirectories(resultsDir);
            Files.writeString(resultsDir.resolve("environment.properties"),
                    "BASE_URI=" + baseUrl + "\n"
                            + "suite=kakum-lodge-api-tests\n"
                            + "maxStayNights=90 (default API configuration)\n"
                            + "runStarted=" + Instant.now() + "\n");
        } catch (IOException ignored) {
            // Environment metadata is best-effort; it must never fail a test.
        }
    }

    @AfterEach
    void cleanUpCreatedCabins() {
        for (int i = createdCabins.size() - 1; i >= 0; i--) {
            long cabinId = createdCabins.get(i);
            try {
                Response bookings = given().when().get("/api/bookings?cabinId={id}", cabinId);
                if (bookings.statusCode() == 200) {
                    for (Number bookingId : bookings.jsonPath().getList("id", Number.class)) {
                        given().when().delete("/api/bookings/{id}", bookingId.longValue());
                    }
                }
                given().when().delete("/api/cabins/{id}", cabinId);
            } catch (RuntimeException ignored) {
                // Best-effort cleanup; a test's own assertions decide pass/fail.
            }
        }
        createdCabins.clear();
    }

    // ---------------------------------------------------------------- fixtures

    /** Registers a cabin created directly in a test so it is removed after the test. */
    protected void trackCabin(long cabinId) {
        createdCabins.add(cabinId);
    }

    /** Creates a cabin through the API, tracks it for cleanup, and returns its id. */
    protected long createCabin(String name, int sleeps, BigDecimal nightlyRate) {
        String body = TestData.cabinBody(name, sleeps, nightlyRate);
        Response response = given().contentType(ContentType.JSON).body(body).when().post("/api/cabins");
        assertThat(response.statusCode())
                .as("fixture cabin creation must succeed; body was: %s", response.asString())
                .isEqualTo(201);
        long id = response.jsonPath().getLong("id");
        createdCabins.add(id);
        return id;
    }

    /** Fresh cabin with sleeps 3 and nightly rate 700.00, unique name, tracked for cleanup. */
    protected long createCabin() {
        return createCabin(3, 700.00);
    }

    protected long createCabin(int sleeps, double nightlyRate) {
        String name = "Test Cabin " + UUID.randomUUID().toString().substring(0, 8);
        return createCabin(name, sleeps, BigDecimal.valueOf(nightlyRate));
    }

    protected RequestSpecification jsonRequest() {
        return given().contentType(ContentType.JSON).accept(ContentType.JSON);
    }

    protected Response postReliable(long cabinId, String idempotencyKey, String body) {
        RequestSpecification request = jsonRequest().body(body);
        if (idempotencyKey != null) {
            request = request.header("Idempotency-Key", idempotencyKey);
        }
        return request.when().post("/api/cabins/{cabinId}/bookings", cabinId);
    }

    protected Response postReliable(long cabinId, String body) {
        return postReliable(cabinId, TestData.newKey(), body);
    }

    /** Creates a booking via the retry-safe endpoint and asserts 201; returns the booking id. */
    protected long createReliableBooking(long cabinId, String key, String checkIn, String checkOut,
                                         int guests, String guestName, String phone) {
        Response response = postReliable(cabinId, key,
                TestData.reliableBody(checkIn, checkOut, guests, guestName, phone));
        assertThat(response.statusCode())
                .as("fixture reliable booking must succeed; body was: %s", response.asString())
                .isEqualTo(201);
        return response.jsonPath().getLong("id");
    }

    protected long createReliableBooking(long cabinId, String checkIn, String checkOut, int guests) {
        return createReliableBooking(cabinId, TestData.newKey(), checkIn, checkOut, guests,
                TestData.GUEST_NAME, TestData.PHONE);
    }

    protected Response postLegacy(String body) {
        return given().contentType(ContentType.JSON).body(body).when().post("/api/bookings");
    }

    protected Response postLegacy(long cabinId, String checkIn, String checkOut, int guests,
                                  String guestName, String phone) {
        return postLegacy(TestData.legacyBody(cabinId, checkIn, checkOut, guests, guestName, phone));
    }

    /** Creates a booking via the legacy front-desk endpoint and asserts 201; returns the booking id. */
    protected long createLegacyBooking(long cabinId, String checkIn, String checkOut, int guests,
                                       String guestName, String phone) {
        Response response = postLegacy(cabinId, checkIn, checkOut, guests, guestName, phone);
        assertThat(response.statusCode())
                .as("fixture legacy booking must succeed; body was: %s", response.asString())
                .isEqualTo(201);
        return response.jsonPath().getLong("id");
    }

    protected Response putLegacyBooking(long bookingId, String body) {
        return given().contentType(ContentType.JSON).body(body)
                .when().put("/api/bookings/{id}", bookingId);
    }

    // ---------------------------------------------------------------- queries

    protected Response getBookingsForCabin(long cabinId) {
        return given().when().get("/api/bookings?cabinId={id}", cabinId);
    }

    protected List<Long> bookingIdsForCabin(long cabinId) {
        Response response = getBookingsForCabin(cabinId);
        assertThat(response.statusCode()).as("list bookings for cabin; body: %s", response.asString()).isEqualTo(200);
        return ids(response);
    }

    protected Response getHistory(long bookingId) {
        return given().when().get("/api/bookings/{id}/history", bookingId);
    }

    /** Extracts top-level numeric ids from a JSON array response, in response order. */
    protected static List<Long> ids(Response listResponse) {
        JsonPath json = listResponse.jsonPath();
        List<Number> numbers = json.getList("id", Number.class);
        List<Long> result = new ArrayList<>();
        for (Number number : numbers) {
            result.add(number.longValue());
        }
        return result;
    }

    protected static List<Long> cabinIds(Response listResponse) {
        return ids(listResponse);
    }

    /** Follows a same-origin Location path returned by the API under test. */
    protected Response followLocationPath(String locationPath) {
        return given().accept(ContentType.JSON).when().get(locationPath);
    }
}
