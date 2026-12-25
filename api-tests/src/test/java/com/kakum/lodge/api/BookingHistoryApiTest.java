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

import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@Epic("Kakum Lodge API")
@Feature("Booking history")
class BookingHistoryApiTest extends BaseApiTest {

    private static final String GUEST = "Ama Mensah";
    private static final String PHONE = "0244000111";

    @Test
    @Story("GET /api/bookings/{id}/history")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("A reliable create records exactly one CREATED event with the booking and price snapshot")
    void reliableCreateRecordsOneCreatedEventWithPriceSnapshot() {
        // given: own cabin (sleeps 3, nightly rate 700.00) and a reliable booking for 3 nights
        long cabinId = createCabin("History Cabin", 3, new java.math.BigDecimal("700.00"));
        String key = TestData.newKey();
        Response created = postReliable(cabinId, key,
                TestData.reliableBody("2031-03-10", "2031-03-13", 2, GUEST, PHONE));
        assertThat(created.statusCode()).as("body: %s", created.asString()).isEqualTo(201);
        long bookingId = created.jsonPath().getLong("id");

        // when
        Response response = getHistory(bookingId);

        // then
        JsonPath history = ContractAssertions.assertHistory(response, bookingId, "CREATED");
        Map<String, Object> event = history.getMap("[0]");
        assertThat(((Number) event.get("eventId")).longValue()).isPositive();

        // booking snapshot equals the created booking
        Map<String, Object> snapshot = history.getMap("[0].booking");
        assertThat(((Number) snapshot.get("id")).longValue()).isEqualTo(bookingId);
        assertThat(((Number) snapshot.get("cabinId")).longValue()).isEqualTo(cabinId);
        assertThat(snapshot.get("checkIn")).isEqualTo("2031-03-10");
        assertThat(snapshot.get("checkOut")).isEqualTo("2031-03-13");
        assertThat(((Number) snapshot.get("guests")).intValue()).isEqualTo(2);
        assertThat(snapshot.get("guestName")).isEqualTo(GUEST);
        assertThat(snapshot.get("phone")).isEqualTo(PHONE);

        // immutable pricing snapshot: flat rate x 3 nights
        Map<String, Object> quote = history.getMap("[0].priceQuote");
        assertThat(quote).as("CREATED event priceQuote").isNotNull();
        assertThat(((Number) quote.get("cabinId")).longValue()).isEqualTo(cabinId);
        assertThat(quote.get("from")).isEqualTo("2031-03-10");
        assertThat(quote.get("to")).isEqualTo("2031-03-13");
        assertThat(((Number) quote.get("nights")).intValue()).isEqualTo(3);
        assertThat(((Number) quote.get("total")).doubleValue()).isCloseTo(2100.00, within(0.001));

        List<Map<String, Object>> nightlyRates = history.getList("[0].priceQuote.nightlyRates");
        assertThat(nightlyRates).hasSize(3);
        List<String> expectedDates = List.of("2031-03-10", "2031-03-11", "2031-03-12");
        for (int i = 0; i < 3; i++) {
            assertThat(nightlyRates.get(i).get("date")).isEqualTo(expectedDates.get(i));
            assertThat(((Number) nightlyRates.get(i).get("rate")).doubleValue())
                    .isCloseTo(700.00, within(0.001));
        }
    }

    @Test
    @Story("GET /api/bookings/{id}/history")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("An idempotent replay adds no history event")
    void idempotentReplayAddsNoHistoryEvent() {
        // given
        long cabinId = createCabin();
        String key = TestData.newKey();
        String body = TestData.reliableBody("2031-03-20", "2031-03-22", 2, GUEST, PHONE);
        Response created = postReliable(cabinId, key, body);
        assertThat(created.statusCode()).isEqualTo(201);
        long bookingId = created.jsonPath().getLong("id");

        Response before = getHistory(bookingId);
        ContractAssertions.assertHistory(before, bookingId, "CREATED");
        Map<String, Object> firstEvent = before.jsonPath().getMap("[0]");

        // when: identical retry with the same key
        Response replay = postReliable(cabinId, key, body);

        // then
        assertThat(replay.statusCode()).isEqualTo(201);
        assertThat(replay.jsonPath().getLong("id")).isEqualTo(bookingId);

        JsonPath after = ContractAssertions.assertHistory(getHistory(bookingId), bookingId, "CREATED");
        Map<String, Object> lastEvent = after.getMap("[0]");
        assertThat(lastEvent.get("eventId")).isEqualTo(firstEvent.get("eventId"));
        assertThat(lastEvent.get("occurredAt")).isEqualTo(firstEvent.get("occurredAt"));
    }

    @Test
    @Story("GET /api/bookings/{id}/history")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("History records CREATED -> UPDATED -> DELETED in order and survives a hard delete")
    void historyRecordsCreatedUpdatedDeletedAndSurvivesDelete() {
        // given
        long cabinId = createCabin();
        long bookingId = createReliableBooking(cabinId, TestData.newKey(),
                "2031-03-10", "2031-03-13", 2, GUEST, PHONE);

        // when: front desk updates the booking, then deletes it
        Response updated = putLegacyBooking(bookingId,
                TestData.legacyBody(cabinId, "2031-03-15", "2031-03-17", 1, "Updated Guest", "0200000009"));
        assertThat(updated.statusCode()).as("update body: %s", updated.asString()).isEqualTo(200);
        Response deleted = given().accept("application/json").when().delete("/api/bookings/{id}", bookingId);
        ContractAssertions.assertNoContent(deleted);

        // then: the booking itself is gone...
        ContractAssertions.assertApiError(
                given().accept("application/json").when().get("/api/bookings/{id}", bookingId), 404);

        // ...but the append-only history survives, in order, with snapshots
        JsonPath history = ContractAssertions.assertHistory(getHistory(bookingId), bookingId,
                "CREATED", "UPDATED", "DELETED");

        assertThat(history.getString("[0].booking.guestName")).isEqualTo(GUEST);
        assertThat(history.getString("[0].booking.checkIn")).isEqualTo("2031-03-10");
        assertThat(history.getString("[1].booking.guestName")).isEqualTo("Updated Guest");
        assertThat(history.getString("[1].booking.checkIn")).isEqualTo("2031-03-15");
        assertThat(history.getString("[2].booking.guestName")).isEqualTo("Updated Guest");
        assertThat(history.getString("[2].booking.checkIn")).isEqualTo("2031-03-15");

        long created = history.getLong("[0].eventId");
        long updatedId = history.getLong("[1].eventId");
        long deletedId = history.getLong("[2].eventId");
        assertThat(created).isLessThan(updatedId);
        assertThat(updatedId).isLessThan(deletedId);
    }

    @Test
    @Story("GET /api/bookings/{id}/history")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Legacy booking lifecycle appends CREATED, UPDATED, and DELETED events")
    void legacyBookingLifecycleAppendsEvents() {
        // given
        long cabinId = createCabin();
        long bookingId = createLegacyBooking(cabinId, "2031-04-01", "2031-04-03", 2, GUEST, PHONE);

        // then: after create
        ContractAssertions.assertHistory(getHistory(bookingId), bookingId, "CREATED");

        // when: update
        Response updated = putLegacyBooking(bookingId,
                TestData.legacyBody(cabinId, "2031-04-05", "2031-04-07", 2, "Legacy Updated", PHONE));
        assertThat(updated.statusCode()).as("update body: %s", updated.asString()).isEqualTo(200);

        // then: after update
        ContractAssertions.assertHistory(getHistory(bookingId), bookingId, "CREATED", "UPDATED");

        // when: delete
        ContractAssertions.assertNoContent(
                given().accept("application/json").when().delete("/api/bookings/{id}", bookingId));

        // then: after delete
        JsonPath history = ContractAssertions.assertHistory(getHistory(bookingId), bookingId,
                "CREATED", "UPDATED", "DELETED");
        assertThat(history.getString("[1].booking.guestName")).isEqualTo("Legacy Updated");
    }

    @Test
    @Story("GET /api/bookings/{id}/history")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("A legacy stay longer than 90 nights records a null priceQuote in history")
    @Description("The legacy endpoint accepts stays over the configured maximum; history omits the pricing "
            + "snapshot for those events (priceQuote is present and null) per the contract.")
    void overlimitLegacyStayRecordsNullPriceQuote() {
        // given: 2031-01-01 -> 2031-04-02 is 91 nights
        long cabinId = createCabin();
        long bookingId = createLegacyBooking(cabinId, "2031-01-01", "2031-04-02", 2, GUEST, PHONE);

        // when
        Response response = getHistory(bookingId);

        // then
        JsonPath history = ContractAssertions.assertHistory(response, bookingId, "CREATED");
        Map<String, Object> event = history.getMap("[0]");
        assertThat(event).containsKey("priceQuote");
        assertThat(event.get("priceQuote")).as("priceQuote must be null for over-limit legacy stays").isNull();
    }

    @Test
    @Story("GET /api/bookings/{id}/history")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("GET history for an id with no booking and no history returns 404 ApiError")
    void unknownBookingIdReturns404() {
        // when
        Response response = getHistory(999999);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 404);
        ContractAssertions.assertMessageContains(error, "booking 999999", "not found");
    }

    @Test
    @Story("GET /api/bookings/{id}/history")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("GET history with a non-numeric id returns 400 with fields.id")
    void nonNumericIdReturns400() {
        // when
        Response response = given().accept("application/json").when().get("/api/bookings/{id}/history", "abc");

        // then
        ContractAssertions.assertApiError(response, 400, "id");
    }
}
