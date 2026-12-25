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

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Epic("Kakum Lodge API")
@Feature("Retry-safe booking: happy path and validation")
class ReliableBookingValidationTest extends BaseApiTest {

    private static final String CHECK_IN = "2031-03-10";
    private static final String CHECK_OUT = "2031-03-13";

    // ------------------------------------------------------------ happy paths

    @Test
    @Story("POST /api/cabins/{cabinId}/bookings")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("Reliable booking creates a booking with Location, a full body, and a CREATED history event")
    @Description("Covers E12 happy path: 201 + Location /api/bookings/{id}, BookingResponse body, GET resolves "
            + "it, the cabin lists exactly this booking, and history holds one CREATED event with pricing.")
    void reliableBookingCreatesBookingWithLocationAndHistory() {
        // given
        long cabinId = createCabin("Reliable Cabin", 3, new BigDecimal("700.00"));
        String key = TestData.newKey();
        String body = TestData.reliableBody(CHECK_IN, CHECK_OUT, 2, TestData.GUEST_NAME, TestData.PHONE);

        // when
        Response response = postReliable(cabinId, key, body);

        // then: 201, Location, schema, full body
        assertThat(response.statusCode()).as("body: %s", response.asString()).isEqualTo(201);
        long id = response.jsonPath().getLong("id");
        assertThat(id).isPositive();
        String locationPath = ContractAssertions.assertLocation(response, "bookings", id);
        ContractAssertions.assertBookingBody(response, id, cabinId, CHECK_IN, CHECK_OUT, 2,
                TestData.GUEST_NAME, TestData.PHONE);

        // then: the Location resolves to the same booking
        Response fetched = followLocationPath(locationPath);
        assertThat(fetched.statusCode()).isEqualTo(200);
        ContractAssertions.assertBookingBody(fetched, id, cabinId, CHECK_IN, CHECK_OUT, 2,
                TestData.GUEST_NAME, TestData.PHONE);

        // then: the cabin has exactly this one booking
        assertThat(bookingIdsForCabin(cabinId)).containsExactly(id);

        // then: history has one CREATED event with the flat-rate price snapshot
        JsonPath history = ContractAssertions.assertHistory(getHistory(id), id, "CREATED");
        Map<String, Object> quote = history.getMap("[0].priceQuote");
        assertThat(quote).isNotNull();
        assertThat(((Number) quote.get("nights")).intValue()).isEqualTo(3);
        assertThat(((Number) quote.get("total")).doubleValue()).isCloseTo(2100.00, within(0.001));
        assertThat(history.getList("[0].priceQuote.nightlyRates")).hasSize(3);
    }

    @Test
    @Story("POST /api/cabins/{cabinId}/bookings")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("A stay of exactly 90 nights is accepted at the configured maximum boundary")
    void reliableBookingAcceptsStayOfExactly90Nights() {
        // given: 2031-06-01 -> 2031-08-30 is exactly 90 nights
        long cabinId = createCabin();

        // when
        Response response = postReliable(cabinId, TestData.newKey(),
                TestData.reliableBody("2031-06-01", "2031-08-30", 2));

        // then
        assertThat(response.statusCode()).as("body: %s", response.asString()).isEqualTo(201);
        long id = response.jsonPath().getLong("id");
        ContractAssertions.assertLocation(response, "bookings", id);
        ContractAssertions.assertBookingBody(response, id, cabinId, "2031-06-01", "2031-08-30", 2,
                TestData.GUEST_NAME, TestData.PHONE);

        JsonPath history = ContractAssertions.assertHistory(getHistory(id), id, "CREATED");
        assertThat(history.getInt("[0].priceQuote.nights")).isEqualTo(90);
        assertThat(history.getDouble("[0].priceQuote.total")).isCloseTo(63000.00, within(0.001));
        assertThat(history.getList("[0].priceQuote.nightlyRates")).hasSize(90);
    }

    @Test
    @Story("POST /api/cabins/{cabinId}/bookings")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Back-to-back stays are allowed on both sides because intervals are half-open [checkIn, checkOut)")
    void adjacentStaysAreAllowedOnBothSides() {
        // given: existing booking [2031-07-10, 2031-07-13)
        long cabinId = createCabin();
        long existing = createReliableBooking(cabinId, "2031-07-10", "2031-07-13", 2);

        // when: a stay starting on the existing checkout day, and one ending on the existing check-in day
        Response after = postReliable(cabinId, TestData.newKey(),
                TestData.reliableBody("2031-07-13", "2031-07-15", 2));
        Response before = postReliable(cabinId, TestData.newKey(),
                TestData.reliableBody("2031-07-08", "2031-07-10", 2));

        // then
        assertThat(after.statusCode()).as("after body: %s", after.asString()).isEqualTo(201);
        assertThat(before.statusCode()).as("before body: %s", before.asString()).isEqualTo(201);
        assertThat(bookingIdsForCabin(cabinId))
                .containsExactlyInAnyOrder(existing, after.jsonPath().getLong("id"), before.jsonPath().getLong("id"));
    }

    @Test
    @Story("POST /api/cabins/{cabinId}/bookings")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Overlap checks are scoped to one cabin: the same dates can be booked in another cabin")
    void bookingOnDifferentCabinWithSameDatesIsAllowed() {
        // given
        long cabinA = createCabin();
        long cabinB = createCabin();
        long bookingA = createReliableBooking(cabinA, "2031-07-20", "2031-07-23", 2);

        // when: identical dates, different cabin, new key
        Response response = postReliable(cabinB, TestData.newKey(),
                TestData.reliableBody("2031-07-20", "2031-07-23", 2));

        // then
        assertThat(response.statusCode()).as("body: %s", response.asString()).isEqualTo(201);
        assertThat(bookingIdsForCabin(cabinA)).containsExactly(bookingA);
        assertThat(bookingIdsForCabin(cabinB)).containsExactly(response.jsonPath().getLong("id"));
    }

    @Test
    @Story("POST /api/cabins/{cabinId}/bookings")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("Past and far-future dates are accepted (the contract allows front-desk backfill)")
    void pastAndFarFutureDatesAreAccepted() {
        // given
        long cabinId = createCabin();

        // when
        Response past = postReliable(cabinId, TestData.newKey(),
                TestData.reliableBody("2020-01-01", "2020-01-03", 2));
        Response future = postReliable(cabinId, TestData.newKey(),
                TestData.reliableBody("2035-01-01", "2035-01-03", 2));

        // then
        assertThat(past.statusCode()).as("past body: %s", past.asString()).isEqualTo(201);
        assertThat(future.statusCode()).as("future body: %s", future.asString()).isEqualTo(201);
    }

    @Test
    @Story("POST /api/cabins/{cabinId}/bookings")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("Phone numbers with 7 or 15 digits and an optional leading + are accepted")
    void validPhoneFormatsAreAccepted() {
        // given
        long cabinId = createCabin();
        List<String> phones = List.of("1234567", "123456789012345", "+123456789012345");
        List<String> checkOuts = List.of("2031-08-02", "2031-08-04", "2031-08-06");

        // when / then
        String checkIn = "2031-08-01";
        for (int i = 0; i < phones.size(); i++) {
            Response response = postReliable(cabinId, TestData.newKey(),
                    TestData.reliableBody(checkIn, checkOuts.get(i), 1, "Phone Guest", phones.get(i)));
            assertThat(response.statusCode()).as("phone %s body: %s", phones.get(i), response.asString())
                    .isEqualTo(201);
            assertThat(response.jsonPath().getString("phone")).isEqualTo(phones.get(i));
            checkIn = checkOuts.get(i);
        }
    }

    // ------------------------------------------------------- Idempotency-Key

    @Test
    @Story("Validation")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("POST reliable booking without Idempotency-Key returns 400 with fields['Idempotency-Key']")
    void missingIdempotencyKeyReturns400() {
        // given
        long cabinId = createCabin();
        String body = TestData.reliableBody(CHECK_IN, CHECK_OUT, 2);

        // when
        Response response = postReliable(cabinId, null, body);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, "Idempotency-Key");
        assertThat(error.getString("message")).isEqualTo("Invalid Idempotency-Key header");
        ContractAssertions.assertFieldContains(error, "Idempotency-Key", "must not be blank");
        assertThat(bookingIdsForCabin(cabinId)).isEmpty();
    }

    @Test
    @Story("Validation")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("POST reliable booking with blank Idempotency-Key returns 400 with fields['Idempotency-Key']")
    void blankIdempotencyKeyReturns400() {
        // given
        long cabinId = createCabin();
        String body = TestData.reliableBody(CHECK_IN, CHECK_OUT, 2);

        // when: empty header value, then whitespace-only header value
        Response empty = postReliable(cabinId, "", body);
        Response whitespace = postReliable(cabinId, "   ", body);

        // then
        JsonPath emptyError = ContractAssertions.assertApiError(empty, 400, "Idempotency-Key");
        assertThat(emptyError.getString("message")).isEqualTo("Invalid Idempotency-Key header");
        JsonPath whitespaceError = ContractAssertions.assertApiError(whitespace, 400, "Idempotency-Key");
        assertThat(whitespaceError.getString("message")).isEqualTo("Invalid Idempotency-Key header");
        assertThat(bookingIdsForCabin(cabinId)).isEmpty();
    }

    static Stream<String> invalidIdempotencyKeys() {
        return Stream.of(
                "abc",
                "123e4567-e89b-12d3-a456-42661417400",          // 35 chars
                "123e4567e89b12d3a456426614174000",             // no hyphens
                "{123e4567-e89b-12d3-a456-426614174000}",       // braces
                "g23e4567-e89b-12d3-a456-426614174000",         // non-hex character
                "123e4567-e89b-12d3-a456-426614174000-extra",   // valid UUID plus suffix
                "123e4567-e89b-12d3-a456-4266141740000"         // 37 chars
        );
    }

    @ParameterizedTest(name = "[{index}] key = {0}")
    @MethodSource("invalidIdempotencyKeys")
    @Story("Validation")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("POST reliable booking with a non-canonical UUID Idempotency-Key returns 400")
    void nonUuidIdempotencyKeyReturns400(String badKey) {
        // given
        long cabinId = createCabin();
        String body = TestData.reliableBody(CHECK_IN, CHECK_OUT, 2);

        // when
        Response response = postReliable(cabinId, badKey, body);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, "Idempotency-Key");
        assertThat(error.getString("message")).isEqualTo("Invalid Idempotency-Key header");
        ContractAssertions.assertFieldContains(error, "Idempotency-Key", "valid uuid");
        assertThat(bookingIdsForCabin(cabinId)).isEmpty();
    }

    // ------------------------------------------------------- body validation

    static Stream<Arguments> invalidReliableBodies() {
        return Stream.of(
                arguments("{}", new String[]{"checkIn", "checkOut", "guests", "guestName", "phone"}),
                arguments(TestData.reliableBody(null, CHECK_OUT, 2), new String[]{"checkIn"}),
                arguments(TestData.reliableBody(CHECK_IN, null, 2), new String[]{"checkOut"}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, null, TestData.GUEST_NAME, TestData.PHONE),
                        new String[]{"guests"}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, 2, null, TestData.PHONE), new String[]{"guestName"}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, 2, TestData.GUEST_NAME, null), new String[]{"phone"}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, 0), new String[]{"guests"}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, -1), new String[]{"guests"}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, 2, "", TestData.PHONE), new String[]{"guestName"}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, 2, "   ", TestData.PHONE), new String[]{"guestName"}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, 2, "x".repeat(101), TestData.PHONE), new String[]{"guestName"}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, 2, TestData.GUEST_NAME, ""), new String[]{"phone"}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, 2, TestData.GUEST_NAME, "123456"), new String[]{"phone"}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, 2, TestData.GUEST_NAME, "1234567890123456"), new String[]{"phone"}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, 2, TestData.GUEST_NAME, "0244 000 111"), new String[]{"phone"}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, 2, TestData.GUEST_NAME, "abcdefgh"), new String[]{"phone"}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, 2, TestData.GUEST_NAME, "+123456"), new String[]{"phone"})
        );
    }

    @ParameterizedTest(name = "[{index}] invalid body -> fields {1}")
    @MethodSource("invalidReliableBodies")
    @Story("Validation")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("POST reliable booking with missing or invalid fields returns 400 with field-level detail")
    void invalidReliableBookingBodyReturns400(String body, String[] expectedFields) {
        // given
        long cabinId = createCabin();

        // when
        Response response = postReliable(cabinId, TestData.newKey(), body);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, expectedFields);
        assertThat(error.getString("message")).isEqualTo("Invalid request");
        assertThat(bookingIdsForCabin(cabinId)).as("no booking should be created").isEmpty();
    }

    static Stream<Arguments> invalidReliableDateOrderBodies() {
        return Stream.of(
                arguments(TestData.reliableBody("2031-03-10", "2031-03-10", 2)),
                arguments(TestData.reliableBody("2031-03-10", "2031-03-09", 2)),
                arguments(TestData.reliableBody("2031-03-10", "2031-02-08", 2))
        );
    }

    @ParameterizedTest(name = "[{index}] checkOut not after checkIn")
    @MethodSource("invalidReliableDateOrderBodies")
    @Story("Validation")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("POST reliable booking with checkOut not after checkIn returns 400 with fields.checkOut")
    void checkOutNotAfterCheckInReturns400(String body) {
        // given
        long cabinId = createCabin();

        // when
        Response response = postReliable(cabinId, TestData.newKey(), body);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, "checkOut");
        assertThat(error.getString("message")).isEqualTo("Check-out must be after check-in");
        assertThat(error.getString("fields.checkOut")).isEqualTo("must be after check-in");
        assertThat(bookingIdsForCabin(cabinId)).isEmpty();
    }

    @Test
    @Story("Validation")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("POST reliable booking for 91 nights returns 400 with fields.checkOut naming the 90-night limit")
    void stayLongerThan90NightsReturns400() {
        // given: 2031-02-01 -> 2031-05-03 is 91 nights (28 + 31 + 30 + 2)
        long cabinId = createCabin();

        // when
        Response response = postReliable(cabinId, TestData.newKey(),
                TestData.reliableBody("2031-02-01", "2031-05-03", 2));

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, "checkOut");
        assertThat(error.getString("message")).isEqualTo("Stay exceeds the maximum length");
        ContractAssertions.assertFieldContains(error, "checkOut", "90", "nights");
        assertThat(bookingIdsForCabin(cabinId)).isEmpty();
    }

    @Test
    @Story("Validation")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("POST reliable booking with more guests than the cabin sleeps returns 400 with fields.guests")
    void guestsOverCabinCapacityReturns400() {
        // given: own cabin with sleeps = 2
        long cabinId = createCabin(2, 700.00);

        // when
        Response response = postReliable(cabinId, TestData.newKey(),
                TestData.reliableBody(CHECK_IN, CHECK_OUT, 3));

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, "guests");
        assertThat(error.getString("message")).isEqualTo("Guests exceed cabin capacity");
        ContractAssertions.assertFieldContains(error, "guests", "must not exceed 2");
        assertThat(bookingIdsForCabin(cabinId)).isEmpty();
    }

    static Stream<Arguments> malformedReliableBodies() {
        return Stream.of(
                arguments("{", new String[]{}),
                arguments(TestData.reliableBody(CHECK_IN, CHECK_OUT, 2)
                        .replace("\"guests\":2", "\"guests\":\"two\""), new String[]{"guests"}),
                arguments(TestData.reliableBody("10-03-2031", CHECK_OUT, 2), new String[]{"checkIn"}),
                arguments(TestData.reliableBody(CHECK_IN, "2031-02-30", 2), new String[]{"checkOut"})
        );
    }

    @ParameterizedTest(name = "[{index}] malformed or wrong-typed JSON")
    @MethodSource("malformedReliableBodies")
    @Story("Validation")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("POST reliable booking with malformed or wrong-typed JSON returns 400 ApiError")
    void malformedOrWrongTypedJsonReturns400(String body, String[] expectedFields) {
        // given
        long cabinId = createCabin();

        // when
        Response response = postReliable(cabinId, TestData.newKey(), body);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, expectedFields);
        assertThat(error.getString("message")).isEqualTo("Invalid request");
        for (String field : expectedFields) {
            assertThat(error.getString("fields." + field)).isEqualTo("invalid value");
        }
        assertThat(bookingIdsForCabin(cabinId)).isEmpty();
    }

    // --------------------------------------------- not found / media / paths

    @Test
    @Story("Validation")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("POST reliable booking for an unknown cabin returns 404 ApiError and stores nothing")
    void unknownCabinReturns404() {
        // when
        Response response = postReliable(999999, TestData.newKey(),
                TestData.reliableBody(CHECK_IN, CHECK_OUT, 2));

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 404);
        ContractAssertions.assertMessageContains(error, "cabin 999999", "not found");
        assertThat(bookingIdsForCabin(999999)).isEmpty();
    }

    @Test
    @Story("Validation")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("POST reliable booking with a non-numeric cabinId returns 400 with fields.cabinId")
    void nonNumericCabinIdReturns400() {
        // when
        Response response = given().contentType("application/json").accept("application/json")
                .header("Idempotency-Key", TestData.newKey())
                .body(TestData.reliableBody(CHECK_IN, CHECK_OUT, 2))
                .when().post("/api/cabins/{cabinId}/bookings", "abc");

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, "cabinId");
        assertThat(error.getString("message")).isEqualTo("Invalid request");
        assertThat(error.getString("fields.cabinId")).isEqualTo("invalid value");
    }

    @Test
    @Story("Validation")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("POST reliable booking with a non-JSON content type returns 415 ApiError")
    void nonJsonContentTypeReturns415() {
        // given
        long cabinId = createCabin();

        // when
        Response response = given().contentType("text/plain")
                .header("Idempotency-Key", TestData.newKey())
                .body(TestData.reliableBody(CHECK_IN, CHECK_OUT, 2))
                .when().post("/api/cabins/{cabinId}/bookings", cabinId);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 415);
        assertThat(error.getString("message")).isEqualTo("Unsupported media type");
        assertThat(bookingIdsForCabin(cabinId)).isEmpty();
    }
}
