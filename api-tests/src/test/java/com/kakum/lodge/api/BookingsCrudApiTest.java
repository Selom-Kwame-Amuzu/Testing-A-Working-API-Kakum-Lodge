package com.kakum.lodge.api;

import com.kakum.lodge.api.support.BaseApiTest;
import com.kakum.lodge.api.support.ContractAssertions;
import com.kakum.lodge.api.support.TestData;
import io.qameta.allure.Description;
import io.qameta.allure.Epic;
import io.qameta.allure.Feature;
import io.qameta.allure.Severity;
import io.qameta.allure.SeverityLevel;
import io.qameta.allure.Story;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Covers the legacy front-desk booking CRUD endpoints (E6-E10).
 *
 * <p>Documented limitation of these endpoints: {@code POST /api/bookings} and
 * {@code PUT /api/bookings/{id}} do not enforce overlap detection, idempotency,
 * or cabin capacity. The tests below assert that current contract; the retry
 * and overlap guarantees belong to {@code POST /api/cabins/{cabinId}/bookings}.</p>
 */
@Epic("Kakum Lodge API")
@Feature("Bookings (front-desk CRUD)")
class BookingsCrudApiTest extends BaseApiTest {

    private static final String CHECK_IN = "2031-04-01";
    private static final String CHECK_OUT = "2031-04-04";
    private static final String GUEST = "Kofi Boateng";
    private static final String PHONE = "+233244000111";

    // ------------------------------------------------------------ GET /api/bookings

    @Test
    @Story("GET /api/bookings")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("GET /api/bookings returns bookings ordered by id and includes the seed bookings")
    void listBookingsReturnsOrderedArrayContainingSeeds() {
        // when
        Response response = given().accept("application/json").when().get("/api/bookings");

        // then
        assertThat(response.statusCode()).as("body: %s", response.asString()).isEqualTo(200);
        ContractAssertions.assertJsonResponse(response);
        ContractAssertions.assertMatchesSchema(response, "BookingResponseList");

        assertThat(ids(response)).isSorted().doesNotHaveDuplicates().contains(1L, 2L);

        List<Map<String, Object>> bookings = response.jsonPath().getList("$");
        assertBooking(bookings, 1, 2, "2026-12-20", "2026-12-23", 3, "Test Guest One", "0000000001");
        assertBooking(bookings, 2, 1, "2026-12-27", "2026-12-29", 2, "Test Guest Two", "0000000002");
    }

    @Test
    @Story("GET /api/bookings?cabinId=")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("GET /api/bookings?cabinId= returns only that cabin's bookings, and [] for an unknown cabin")
    void listBookingsFilteredByCabinReturnsOnlyThatCabin() {
        // given
        long cabinId = createCabin();
        long bookingId = createLegacyBooking(cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);

        // when: own cabin
        Response own = getBookingsForCabin(cabinId);

        // then
        assertThat(own.statusCode()).as("body: %s", own.asString()).isEqualTo(200);
        ContractAssertions.assertMatchesSchema(own, "BookingResponseList");
        assertThat(ids(own)).containsExactly(bookingId);

        // when: seed cabin 2 (booking 1 belongs to it)
        Response seedCabin = getBookingsForCabin(2);

        // then
        assertThat(seedCabin.statusCode()).isEqualTo(200);
        List<Long> seedIds = ids(seedCabin);
        assertThat(seedIds).contains(1L);
        for (Map<String, Object> booking : seedCabin.jsonPath().<Map<String, Object>>getList("$")) {
            assertThat(((Number) booking.get("cabinId")).longValue()).isEqualTo(2L);
        }

        // when: unknown cabin
        Response unknown = getBookingsForCabin(987654);

        // then
        assertThat(unknown.statusCode()).isEqualTo(200);
        assertThat(ids(unknown)).isEmpty();
    }

    @Test
    @Story("GET /api/bookings?cabinId=")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("GET /api/bookings with a non-numeric cabinId filter returns 400 with fields.cabinId")
    void listBookingsWithNonNumericCabinFilterReturns400() {
        // when
        Response response = given().accept("application/json").when().get("/api/bookings?cabinId=abc");

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, "cabinId");
        assertThat(error.getString("message")).isEqualTo("Invalid request");
        assertThat(error.getString("fields.cabinId")).isEqualTo("invalid value");
    }

    // ------------------------------------------------------- GET /api/bookings/{id}

    @Test
    @Story("GET /api/bookings/{id}")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("GET /api/bookings/{id} returns the matching BookingResponse")
    void getBookingByIdReturnsMatchingBooking() {
        // given
        long cabinId = createCabin();
        long bookingId = createLegacyBooking(cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);

        // when
        Response response = given().accept("application/json").when().get("/api/bookings/{id}", bookingId);

        // then
        assertThat(response.statusCode()).as("body: %s", response.asString()).isEqualTo(200);
        ContractAssertions.assertBookingBody(response, bookingId, cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);
    }

    @Test
    @Story("GET /api/bookings/{id}")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("GET an unknown booking returns 404 ApiError")
    void getUnknownBookingReturns404ApiError() {
        // when
        Response response = given().accept("application/json").when().get("/api/bookings/{id}", 999999);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 404);
        ContractAssertions.assertMessageContains(error, "booking 999999", "not found");
    }

    @Test
    @Story("GET /api/bookings/{id}")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("GET a booking with a non-numeric id returns 400 with fields.id")
    void getBookingWithNonNumericIdReturns400() {
        // when
        Response response = given().accept("application/json").when().get("/api/bookings/{id}", "abc");

        // then
        ContractAssertions.assertApiError(response, 400, "id");
    }

    // ------------------------------------------------------------ POST /api/bookings

    @Test
    @Story("POST /api/bookings")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("POST /api/bookings returns 201, a Location header, and persists the booking")
    void createBookingReturns201LocationAndPersists() {
        // given
        long cabinId = createCabin();

        // when
        Response response = postLegacy(cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);

        // then
        assertThat(response.statusCode()).as("body: %s", response.asString()).isEqualTo(201);
        long id = response.jsonPath().getLong("id");
        assertThat(id).isPositive();
        String locationPath = ContractAssertions.assertLocation(response, "bookings", id);
        ContractAssertions.assertBookingBody(response, id, cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);

        Response fetched = followLocationPath(locationPath);
        assertThat(fetched.statusCode()).isEqualTo(200);
        ContractAssertions.assertBookingBody(fetched, id, cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);
        assertThat(bookingIdsForCabin(cabinId)).contains(id);
    }

    @Test
    @Story("POST /api/bookings")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Legacy POST /api/bookings deliberately applies no overlap or idempotency rules")
    @Description("Documents the documented limitation: repeating the same legacy payload, including overlapping "
            + "dates for the same cabin, creates a new booking each time. The retry-safe/overlap guarantees are "
            + "tested against POST /api/cabins/{cabinId}/bookings.")
    void createBookingAppliesNoOverlapOrIdempotencyRules() {
        // given
        long cabinId = createCabin();

        // when
        Response first = postLegacy(cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);
        Response second = postLegacy(cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);
        Response third = postLegacy(cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);

        // then
        for (Response response : List.of(first, second, third)) {
            assertThat(response.statusCode()).as("body: %s", response.asString()).isEqualTo(201);
        }
        long firstId = first.jsonPath().getLong("id");
        long secondId = second.jsonPath().getLong("id");
        long thirdId = third.jsonPath().getLong("id");
        assertThat(List.of(firstId, secondId, thirdId)).doesNotHaveDuplicates();
        assertThat(bookingIdsForCabin(cabinId)).containsExactlyInAnyOrder(firstId, secondId, thirdId);
    }

    static Stream<Arguments> invalidLegacyBodies() {
        return Stream.of(
                arguments(TestData.legacyBody(null, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE), "cabinId"),
                arguments(TestData.legacyBody(1L, null, CHECK_OUT, 2, GUEST, PHONE), "checkIn"),
                arguments(TestData.legacyBody(1L, CHECK_IN, null, 2, GUEST, PHONE), "checkOut"),
                arguments(TestData.legacyBody(1L, CHECK_IN, CHECK_OUT, null, GUEST, PHONE), "guests"),
                arguments(TestData.legacyBody(1L, CHECK_IN, CHECK_OUT, 0, GUEST, PHONE), "guests"),
                arguments(TestData.legacyBody(1L, CHECK_IN, CHECK_OUT, -1, GUEST, PHONE), "guests"),
                arguments(TestData.legacyBody(1L, CHECK_IN, CHECK_OUT, 2, null, PHONE), "guestName"),
                arguments(TestData.legacyBody(1L, CHECK_IN, CHECK_OUT, 2, "   ", PHONE), "guestName"),
                arguments(TestData.legacyBody(1L, CHECK_IN, CHECK_OUT, 2, "x".repeat(101), PHONE), "guestName"),
                arguments(TestData.legacyBody(1L, CHECK_IN, CHECK_OUT, 2, GUEST, null), "phone"),
                arguments(TestData.legacyBody(1L, CHECK_IN, CHECK_OUT, 2, GUEST, ""), "phone"),
                arguments(TestData.legacyBody(1L, CHECK_IN, CHECK_OUT, 2, GUEST, "12345"), "phone"),
                arguments(TestData.legacyBody(1L, CHECK_IN, CHECK_OUT, 2, GUEST, "1234567890123456"), "phone"),
                arguments(TestData.legacyBody(1L, CHECK_IN, CHECK_OUT, 2, GUEST, "0244 000 111"), "phone"),
                arguments(TestData.legacyBody(1L, CHECK_IN, CHECK_OUT, 2, GUEST, "abcdefg"), "phone")
        );
    }

    @ParameterizedTest(name = "{index}: invalid {1}")
    @MethodSource("invalidLegacyBodies")
    @Story("POST /api/bookings")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("POST /api/bookings with a missing or invalid field returns 400 naming the field")
    void createBookingWithMissingOrInvalidFieldsReturns400(String body, String expectedField) {
        // given
        long cabinId = createCabin();
        String bodyForCabin = body.replaceFirst("\"cabinId\":1", "\"cabinId\":" + cabinId);

        // when
        Response response = postLegacy(bodyForCabin);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, expectedField);
        assertThat(error.getString("message")).isEqualTo("Invalid request");
        assertThat(bookingIdsForCabin(cabinId)).as("no booking should be created").isEmpty();
    }

    static Stream<Arguments> legacyDateOrderBodies() {
        return Stream.of(
                arguments(TestData.legacyBody(1L, CHECK_IN, CHECK_IN, 2, GUEST, PHONE)),
                arguments(TestData.legacyBody(1L, CHECK_IN, "2031-03-31", 2, GUEST, PHONE))
        );
    }

    @ParameterizedTest(name = "{index}: checkOut not after checkIn")
    @MethodSource("legacyDateOrderBodies")
    @Story("POST /api/bookings")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("POST /api/bookings with checkOut not after checkIn returns 400 with fields.checkOut")
    void createBookingWithCheckOutNotAfterCheckInReturns400(String body) {
        // given
        long cabinId = createCabin();
        String bodyForCabin = body.replaceFirst("\"cabinId\":1", "\"cabinId\":" + cabinId);

        // when
        Response response = postLegacy(bodyForCabin);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, "checkOut");
        assertThat(error.getString("message")).isEqualTo("Check-out must be after check-in");
        assertThat(error.getString("fields.checkOut")).isEqualTo("must be after check-in");
        assertThat(bookingIdsForCabin(cabinId)).isEmpty();
    }

    @Test
    @Story("POST /api/bookings")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("POST /api/bookings for an unknown cabin returns 404 ApiError")
    void createBookingForUnknownCabinReturns404() {
        // when
        Response response = postLegacy(999999, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 404);
        ContractAssertions.assertMessageContains(error, "cabin 999999", "not found");
    }

    static Stream<Arguments> malformedLegacyBodies() {
        return Stream.of(
                arguments("{", new String[]{}),
                arguments(TestData.legacyBody(1L, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE)
                        .replace("\"guests\":2", "\"guests\":\"two\""), new String[]{"guests"}),
                arguments(TestData.legacyBody(1L, "not-a-date", CHECK_OUT, 2, GUEST, PHONE), new String[]{"checkIn"})
        );
    }

    @ParameterizedTest(name = "{index}: malformed or wrong-typed JSON")
    @MethodSource("malformedLegacyBodies")
    @Story("POST /api/bookings")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("POST /api/bookings with malformed or wrong-typed JSON returns 400 ApiError")
    void createBookingWithMalformedOrWrongTypedJsonReturns400(String body, String[] expectedFields) {
        // when
        Response response = postLegacy(body);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, expectedFields);
        assertThat(error.getString("message")).isEqualTo("Invalid request");
        for (String field : expectedFields) {
            assertThat(error.getString("fields." + field)).isEqualTo("invalid value");
        }
    }

    @Test
    @Story("POST /api/bookings")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("POST /api/bookings with a non-JSON content type returns 415 ApiError")
    void createBookingWithNonJsonContentTypeReturns415() {
        // given
        long cabinId = createCabin();

        // when
        Response response = given().contentType("text/plain").body("not json")
                .when().post("/api/bookings");

        // then
        ContractAssertions.assertApiError(response, 415);
        assertThat(bookingIdsForCabin(cabinId)).isEmpty();
    }

    // -------------------------------------------------------- PUT /api/bookings/{id}

    @Test
    @Story("PUT /api/bookings/{id}")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("PUT /api/bookings/{id} returns 200 with the updated booking and persists it")
    void updateBookingReturns200AndPersists() {
        // given
        long cabinId = createCabin();
        long bookingId = createLegacyBooking(cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);
        String update = TestData.legacyBody(cabinId, "2031-05-01", "2031-05-03", 1, "Yaa Asantewaa", "0200000009");

        // when
        Response response = putLegacyBooking(bookingId, update);

        // then
        assertThat(response.statusCode()).as("body: %s", response.asString()).isEqualTo(200);
        ContractAssertions.assertBookingBody(response, bookingId, cabinId,
                "2031-05-01", "2031-05-03", 1, "Yaa Asantewaa", "0200000009");

        Response fetched = given().accept("application/json").when().get("/api/bookings/{id}", bookingId);
        assertThat(fetched.statusCode()).isEqualTo(200);
        ContractAssertions.assertBookingBody(fetched, bookingId, cabinId,
                "2031-05-01", "2031-05-03", 1, "Yaa Asantewaa", "0200000009");
    }

    @Test
    @Story("PUT /api/bookings/{id}")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Legacy PUT /api/bookings/{id} deliberately applies no overlap rule")
    void updateBookingAppliesNoOverlapRule() {
        // given: two bookings on the same cabin with different dates
        long cabinId = createCabin();
        long firstId = createLegacyBooking(cabinId, "2031-05-10", "2031-05-12", 2, GUEST, PHONE);
        long secondId = createLegacyBooking(cabinId, "2031-05-15", "2031-05-17", 2, GUEST, PHONE);
        String overlappingUpdate = TestData.legacyBody(cabinId, "2031-05-11", "2031-05-13", 2, GUEST, PHONE);

        // when
        Response response = putLegacyBooking(secondId, overlappingUpdate);

        // then
        assertThat(response.statusCode()).as("body: %s", response.asString()).isEqualTo(200);
        ContractAssertions.assertBookingBody(response, secondId, cabinId,
                "2031-05-11", "2031-05-13", 2, GUEST, PHONE);
        assertThat(bookingIdsForCabin(cabinId)).containsExactlyInAnyOrder(firstId, secondId);
    }

    @Test
    @Story("PUT /api/bookings/{id}")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("PUT an unknown booking or a booking with an unknown cabin returns 404 ApiError")
    void updateUnknownBookingOrUnknownCabinReturns404() {
        // given
        long cabinId = createCabin();
        long bookingId = createLegacyBooking(cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);
        String validBody = TestData.legacyBody(cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);

        // when: unknown booking id
        Response unknownBooking = putLegacyBooking(999999, validBody);

        // then
        JsonPath bookingError = ContractAssertions.assertApiError(unknownBooking, 404);
        ContractAssertions.assertMessageContains(bookingError, "booking 999999", "not found");

        // when: known booking, unknown cabin in body
        Response unknownCabin = putLegacyBooking(bookingId,
                TestData.legacyBody(999999L, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE));

        // then
        JsonPath cabinError = ContractAssertions.assertApiError(unknownCabin, 404);
        ContractAssertions.assertMessageContains(cabinError, "cabin 999999", "not found");

        // and the booking is unchanged
        Response fetched = given().accept("application/json").when().get("/api/bookings/{id}", bookingId);
        ContractAssertions.assertBookingBody(fetched, bookingId, cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);
    }

    @Test
    @Story("PUT /api/bookings/{id}")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("PUT /api/bookings/{id} with invalid input returns 400 or 415 and leaves the booking unchanged")
    void updateBookingWithInvalidInputReturns400Or415() {
        // given
        long cabinId = createCabin();
        long bookingId = createLegacyBooking(cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);

        // when: blank guest name
        Response blankName = putLegacyBooking(bookingId,
                TestData.legacyBody(cabinId, CHECK_IN, CHECK_OUT, 2, "   ", PHONE));
        // then
        ContractAssertions.assertApiError(blankName, 400, "guestName");

        // when: invalid phone
        Response badPhone = putLegacyBooking(bookingId,
                TestData.legacyBody(cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, "12"));
        // then
        ContractAssertions.assertApiError(badPhone, 400, "phone");

        // when: checkOut equals checkIn
        Response badDates = putLegacyBooking(bookingId,
                TestData.legacyBody(cabinId, CHECK_IN, CHECK_IN, 2, GUEST, PHONE));
        // then
        JsonPath dateError = ContractAssertions.assertApiError(badDates, 400, "checkOut");
        ContractAssertions.assertMessageContains(dateError, "check-out must be after check-in");

        // when: non-numeric booking id
        Response nonNumericId = given().contentType("application/json")
                .body(TestData.legacyBody(cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE))
                .when().put("/api/bookings/{id}", "abc");
        // then
        ContractAssertions.assertApiError(nonNumericId, 400, "id");

        // when: non-JSON content type
        Response wrongMedia = given().contentType("text/plain")
                .body(TestData.legacyBody(cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE))
                .when().put("/api/bookings/{id}", bookingId);
        // then
        ContractAssertions.assertApiError(wrongMedia, 415);

        // and the booking is unchanged
        Response fetched = given().accept("application/json").when().get("/api/bookings/{id}", bookingId);
        ContractAssertions.assertBookingBody(fetched, bookingId, cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);
    }

    // ----------------------------------------------------- DELETE /api/bookings/{id}

    @Test
    @Story("DELETE /api/bookings/{id}")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("DELETE /api/bookings/{id} returns 204, removes the booking, keeps history, repeat returns 404")
    void deleteBookingReturns204AndRemovesResource() {
        // given
        long cabinId = createCabin();
        long bookingId = createLegacyBooking(cabinId, CHECK_IN, CHECK_OUT, 2, GUEST, PHONE);

        // when
        Response response = given().accept("application/json").when().delete("/api/bookings/{id}", bookingId);

        // then
        ContractAssertions.assertNoContent(response);

        Response fetched = given().accept("application/json").when().get("/api/bookings/{id}", bookingId);
        ContractAssertions.assertApiError(fetched, 404);

        Response secondDelete = given().accept("application/json").when().delete("/api/bookings/{id}", bookingId);
        ContractAssertions.assertApiError(secondDelete, 404);

        assertThat(bookingIdsForCabin(cabinId)).doesNotContain(bookingId);

        // history survives the hard delete
        Response history = getHistory(bookingId);
        ContractAssertions.assertHistory(history, bookingId, "CREATED", "DELETED");
    }

    @Test
    @Story("DELETE /api/bookings/{id}")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("DELETE unknown or non-numeric booking ids return 404 and 400 ApiError")
    void deleteUnknownOrNonNumericBookingReturns400Or404() {
        // when
        Response unknown = given().accept("application/json").when().delete("/api/bookings/{id}", 999999);
        // then
        ContractAssertions.assertApiError(unknown, 404);

        // when
        Response nonNumeric = given().accept("application/json").when().delete("/api/bookings/{id}", "abc");
        // then
        ContractAssertions.assertApiError(nonNumeric, 400, "id");
    }

    // ---------------------------------------------------------------- helpers

    private static void assertBooking(List<Map<String, Object>> bookings, long id, long cabinId,
                                      String checkIn, String checkOut, int guests,
                                      String guestName, String phone) {
        Map<String, Object> booking = bookings.stream()
                .filter(b -> ((Number) b.get("id")).longValue() == id)
                .findFirst()
                .orElseThrow(() -> new AssertionError("Seed booking " + id + " should be present"));
        assertThat(((Number) booking.get("cabinId")).longValue()).as("booking %d cabinId", id).isEqualTo(cabinId);
        assertThat(booking.get("checkIn")).as("booking %d checkIn", id).isEqualTo(checkIn);
        assertThat(booking.get("checkOut")).as("booking %d checkOut", id).isEqualTo(checkOut);
        assertThat(((Number) booking.get("guests")).intValue()).as("booking %d guests", id).isEqualTo(guests);
        assertThat(booking.get("guestName")).as("booking %d guestName", id).isEqualTo(guestName);
        assertThat(booking.get("phone")).as("booking %d phone", id).isEqualTo(phone);
    }
}
