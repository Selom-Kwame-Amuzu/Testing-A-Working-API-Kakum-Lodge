package com.kakum.lodge.api;

import com.kakum.lodge.api.support.BaseApiTest;
import com.kakum.lodge.api.support.Concurrency;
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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * R1 — Retry safety of POST /api/cabins/{cabinId}/bookings.
 *
 * <p>The BLOCKER proof test is
 * {@link #repeatedCreateWithSameIdempotencyKeyReplaysOriginalAndCreatesNoDuplicate()}.</p>
 */
@Epic("Kakum Lodge API")
@Feature("Retry safety — proof")
class RetrySafetyTest extends BaseApiTest {

    private static final String CHECK_IN = "2031-03-10";
    private static final String CHECK_OUT = "2031-03-13";

    @Test
    @Story("Identical retry with the same Idempotency-Key")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("PROOF: repeating an identical create with the same Idempotency-Key replays 201 and never creates a duplicate")
    @Description("R1 proof. Given a successful create with key K and payload P, sending the exact same request two "
            + "more times must return 201 with the same booking id, Location and body each time, leave exactly one "
            + "booking for the cabin, and add no history event.")
    void repeatedCreateWithSameIdempotencyKeyReplaysOriginalAndCreatesNoDuplicate() {
        // given: an empty cabin, a fresh key, and the canonical create payload
        long cabinId = createCabin("Retry Proof Cabin", 3, new BigDecimal("700.00"));
        String key = TestData.newKey();
        String payload = TestData.reliableBody(CHECK_IN, CHECK_OUT, 2, TestData.GUEST_NAME, TestData.PHONE);
        assertThat(bookingIdsForCabin(cabinId)).as("cabin starts with no bookings").isEmpty();

        // when (step 1): first create
        Response first = postReliable(cabinId, key, payload);
        assertThat(first.statusCode()).as("first create body: %s", first.asString()).isEqualTo(201);
        long bookingId = first.jsonPath().getLong("id");
        String locationPath = ContractAssertions.assertLocation(first, "bookings", bookingId);
        Map<String, Object> originalBody = first.jsonPath().getMap("$");
        ContractAssertions.assertBookingBody(first, bookingId, cabinId, CHECK_IN, CHECK_OUT, 2,
                TestData.GUEST_NAME, TestData.PHONE);

        // when (step 2): retry the byte-identical request with the same key
        Response second = postReliable(cabinId, key, payload);

        // then (step 2): it is a replay of the original 201, not a new booking
        assertThat(second.statusCode()).as("second create body: %s", second.asString()).isEqualTo(201);
        assertThat(second.jsonPath().getLong("id")).as("replayed booking id").isEqualTo(bookingId);
        ContractAssertions.assertLocation(second, "bookings", bookingId);
        assertThat(second.getHeader("Location")).isEqualTo(first.getHeader("Location"));
        assertThat(second.jsonPath().getMap("$")).as("replayed body must equal the original body").isEqualTo(originalBody);
        ContractAssertions.assertBookingBody(second, bookingId, cabinId, CHECK_IN, CHECK_OUT, 2,
                TestData.GUEST_NAME, TestData.PHONE);

        // when (step 3): and a third identical retry
        Response third = postReliable(cabinId, key, payload);

        // then (step 3): still the same single booking
        assertThat(third.statusCode()).as("third create body: %s", third.asString()).isEqualTo(201);
        assertThat(third.jsonPath().getLong("id")).isEqualTo(bookingId);
        ContractAssertions.assertLocation(third, "bookings", bookingId);
        assertThat(third.jsonPath().getMap("$")).isEqualTo(originalBody);

        // then: exactly ONE booking exists for the cabin, and it is the original booking
        List<Long> cabinBookingIds = bookingIdsForCabin(cabinId);
        assertThat(cabinBookingIds).as("retries must not create duplicate bookings").containsExactly(bookingId);

        Response fetched = given().accept("application/json").when().get("/api/bookings/{id}", bookingId);
        assertThat(fetched.statusCode()).isEqualTo(200);
        ContractAssertions.assertBookingBody(fetched, bookingId, cabinId, CHECK_IN, CHECK_OUT, 2,
                TestData.GUEST_NAME, TestData.PHONE);

        // then: retries append no history — still exactly one CREATED event
        JsonPath history = ContractAssertions.assertHistory(getHistory(bookingId), bookingId, "CREATED");
        assertThat(history.getList("$")).hasSize(1);
        assertThat(locationPath).isEqualTo("/api/bookings/" + bookingId);
    }

    @Test
    @Story("Concurrent identical retry with the same Idempotency-Key")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("Concurrent identical requests with the same key all return 201 for one single booking")
    void concurrentIdenticalRequestsWithSameKeyCreateOnlyOneBooking() throws Exception {
        for (int iteration = 0; iteration < 5; iteration++) {
            // given: fresh cabin, key and payload for each iteration
            long cabinId = createCabin();
            String key = TestData.newKey();
            String payload = TestData.reliableBody(CHECK_IN, CHECK_OUT, 2);

            // when: five identical requests start together
            List<java.util.function.Supplier<Response>> tasks = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                tasks.add(() -> postReliable(cabinId, key, payload));
            }
            List<Response> responses = Concurrency.runTogether(tasks);

            // then: every caller gets the same 201 / id / body, and only one booking exists
            long expectedId = responses.get(0).jsonPath().getLong("id");
            Map<String, Object> expectedBody = responses.get(0).jsonPath().getMap("$");
            for (Response response : responses) {
                assertThat(response.statusCode()).as("iteration %d body: %s", iteration, response.asString())
                        .isEqualTo(201);
                assertThat(response.jsonPath().getLong("id")).isEqualTo(expectedId);
                ContractAssertions.assertLocation(response, "bookings", expectedId);
                assertThat(response.jsonPath().getMap("$")).isEqualTo(expectedBody);
            }
            assertThat(bookingIdsForCabin(cabinId)).as("iteration %d must leave one booking", iteration)
                    .containsExactly(expectedId);
            ContractAssertions.assertHistory(getHistory(expectedId), expectedId, "CREATED");
        }
    }

    @Test
    @Story("Idempotency-Key normalisation")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Replaying the same key in a different letter case is treated as the same key")
    void replayWithDifferentKeyCaseIsStillTheSameKey() {
        // given: first create uses the upper-case form of the key
        long cabinId = createCabin();
        String key = TestData.newKey();
        String payload = TestData.reliableBody(CHECK_IN, CHECK_OUT, 2);

        Response first = postReliable(cabinId, key.toUpperCase(), payload);
        assertThat(first.statusCode()).as("first body: %s", first.asString()).isEqualTo(201);
        long bookingId = first.jsonPath().getLong("id");
        Map<String, Object> originalBody = first.jsonPath().getMap("$");

        // when: replay with the lower-case form
        Response replay = postReliable(cabinId, key.toLowerCase(), payload);

        // then: replay, not a duplicate
        assertThat(replay.statusCode()).as("replay body: %s", replay.asString()).isEqualTo(201);
        assertThat(replay.jsonPath().getLong("id")).isEqualTo(bookingId);
        ContractAssertions.assertLocation(replay, "bookings", bookingId);
        assertThat(replay.jsonPath().getMap("$")).isEqualTo(originalBody);
        assertThat(bookingIdsForCabin(cabinId)).containsExactly(bookingId);
    }

    @Test
    @Story("Idempotency-Key reuse with a different request")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("Reusing an Idempotency-Key with a different payload or cabin returns 409 and creates nothing")
    void reusingKeyWithDifferentPayloadReturns409AndCreatesNothing() {
        // given: one successful booking on cabin A with key K
        long cabinA = createCabin();
        long cabinB = createCabin();
        String key = TestData.newKey();
        String payload = TestData.reliableBody(CHECK_IN, CHECK_OUT, 2, TestData.GUEST_NAME, TestData.PHONE);

        Response first = postReliable(cabinA, key, payload);
        assertThat(first.statusCode()).as("first body: %s", first.asString()).isEqualTo(201);
        long originalId = first.jsonPath().getLong("id");
        Map<String, Object> originalBody = first.jsonPath().getMap("$");

        // when / then: each different request reusing key K is rejected with 409
        List<Response> conflicts = List.of(
                postReliable(cabinA, key, TestData.reliableBody(CHECK_IN, CHECK_OUT, 1,
                        TestData.GUEST_NAME, TestData.PHONE)),                               // different guests
                postReliable(cabinA, key, TestData.reliableBody(CHECK_IN, CHECK_OUT, 2,
                        TestData.GUEST_NAME + " ", TestData.PHONE)),                          // trailing space is a different raw value
                postReliable(cabinA, key, TestData.reliableBody("2031-09-10", "2031-09-13", 2,
                        TestData.GUEST_NAME, TestData.PHONE)),                                // different dates
                postReliable(cabinB, key, payload)                                            // same payload, different cabin
        );
        for (Response conflict : conflicts) {
            JsonPath error = ContractAssertions.assertApiError(conflict, 409);
            ContractAssertions.assertMessageContains(error, "idempotency-key", "different request");
        }

        // then: no extra booking exists anywhere, and the original booking is untouched
        assertThat(bookingIdsForCabin(cabinA)).containsExactly(originalId);
        assertThat(bookingIdsForCabin(cabinB)).isEmpty();

        Response fetched = given().accept("application/json").when().get("/api/bookings/{id}", originalId);
        assertThat(fetched.statusCode()).isEqualTo(200);
        assertThat(fetched.jsonPath().getMap("$")).isEqualTo(originalBody);
        ContractAssertions.assertHistory(getHistory(originalId), originalId, "CREATED");
    }

    @Test
    @Story("Failed attempts do not consume an Idempotency-Key")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("A failed create (409, 404, or 400) stores no idempotency record, so the same key can be retried")
    void failedAttemptDoesNotConsumeIdempotencyKey() {
        // (a) overlap 409, then the blocker is cancelled, then the identical request with the same key succeeds
        long cabinId = createCabin();
        long blockerId = createReliableBooking(cabinId, "2031-09-01", "2031-09-04", 2);
        String overlapKey = TestData.newKey();
        String overlapPayload = TestData.reliableBody("2031-09-02", "2031-09-05", 2);

        Response overlap = postReliable(cabinId, overlapKey, overlapPayload);
        ContractAssertions.assertApiError(overlap, 409);
        assertThat(bookingIdsForCabin(cabinId)).containsExactly(blockerId);

        ContractAssertions.assertNoContent(
                given().accept("application/json").when().delete("/api/bookings/{id}", blockerId));
        Response retriedAfterOverlap = postReliable(cabinId, overlapKey, overlapPayload);
        assertThat(retriedAfterOverlap.statusCode()).as("retry after overlap resolved: %s", retriedAfterOverlap.asString())
                .isEqualTo(201);
        long afterOverlapId = retriedAfterOverlap.jsonPath().getLong("id");
        ContractAssertions.assertLocation(retriedAfterOverlap, "bookings", afterOverlapId);
        assertThat(bookingIdsForCabin(cabinId)).containsExactly(afterOverlapId);

        // (b) unknown cabin 404, then the same key + payload against a real cabin succeeds
        String notFoundKey = TestData.newKey();
        String payload = TestData.reliableBody("2031-10-01", "2031-10-04", 2);
        ContractAssertions.assertApiError(postReliable(999999, notFoundKey, payload), 404);

        long realCabin = createCabin();
        Response retriedAfterNotFound = postReliable(realCabin, notFoundKey, payload);
        assertThat(retriedAfterNotFound.statusCode())
                .as("retry after unknown cabin fixed: %s", retriedAfterNotFound.asString()).isEqualTo(201);
        assertThat(bookingIdsForCabin(realCabin)).containsExactly(retriedAfterNotFound.jsonPath().getLong("id"));

        // (c) validation 400, then corrected body with the same key succeeds
        long validationCabin = createCabin();
        String validationKey = TestData.newKey();
        Response invalid = postReliable(validationCabin, validationKey,
                TestData.reliableBody("2031-11-01", "2031-11-01", 2));
        ContractAssertions.assertApiError(invalid, 400, "checkOut");
        assertThat(bookingIdsForCabin(validationCabin)).as("rejected 400 must not create a booking").isEmpty();

        Response retriedAfterValidation = postReliable(validationCabin, validationKey,
                TestData.reliableBody("2031-11-01", "2031-11-04", 2));
        assertThat(retriedAfterValidation.statusCode())
                .as("retry after corrected payload: %s", retriedAfterValidation.asString()).isEqualTo(201);
        long afterValidationId = retriedAfterValidation.jsonPath().getLong("id");
        assertThat(bookingIdsForCabin(validationCabin)).containsExactly(afterValidationId);
        ContractAssertions.assertHistory(getHistory(afterValidationId), afterValidationId, "CREATED");
    }

    @Test
    @Story("Replay after the original booking was deleted")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("Replaying a key whose booking was deleted returns 409 and does not recreate the booking")
    void replayAfterBookingWasDeletedReturns409() {
        // given: a booking created with key K, then deleted through the front desk
        long cabinId = createCabin();
        String key = TestData.newKey();
        String payload = TestData.reliableBody(CHECK_IN, CHECK_OUT, 2);
        Response first = postReliable(cabinId, key, payload);
        assertThat(first.statusCode()).as("first body: %s", first.asString()).isEqualTo(201);
        long bookingId = first.jsonPath().getLong("id");

        ContractAssertions.assertNoContent(
                given().accept("application/json").when().delete("/api/bookings/{id}", bookingId));

        // when: the original request is replayed with the same key
        Response replay = postReliable(cabinId, key, payload);

        // then: 409 Conflict — no ghost 201 pointing at a 404
        JsonPath error = ContractAssertions.assertApiError(replay, 409);
        ContractAssertions.assertMessageContains(error, "no longer exists");

        assertThat(bookingIdsForCabin(cabinId)).as("no ghost booking is recreated").isEmpty();
        ContractAssertions.assertApiError(
                given().accept("application/json").when().get("/api/bookings/{id}", bookingId), 404);
        ContractAssertions.assertHistory(getHistory(bookingId), bookingId, "CREATED", "DELETED");
    }

    @Test
    @Story("Replay after the original booking was updated")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Replaying a key after the booking was updated returns the stored original snapshot, not the updated state")
    void replayAfterBookingWasUpdatedReturnsOriginalSnapshot() {
        // given: booking created with key K and original payload
        long cabinId = createCabin();
        String key = TestData.newKey();
        String originalPayload = TestData.reliableBody(CHECK_IN, CHECK_OUT, 2,
                TestData.GUEST_NAME, TestData.PHONE);
        Response first = postReliable(cabinId, key, originalPayload);
        assertThat(first.statusCode()).as("first body: %s", first.asString()).isEqualTo(201);
        long bookingId = first.jsonPath().getLong("id");
        Map<String, Object> originalBody = first.jsonPath().getMap("$");

        // and: the front desk updates the booking via the legacy endpoint
        Response updated = putLegacyBooking(bookingId,
                TestData.legacyBody(cabinId, "2031-03-20", "2031-03-22", 1, "Updated Guest", "0200000009"));
        assertThat(updated.statusCode()).as("update body: %s", updated.asString()).isEqualTo(200);

        // when: replay the original create request with key K
        Response replay = postReliable(cabinId, key, originalPayload);

        // then: the stored original 201 snapshot is returned
        assertThat(replay.statusCode()).as("replay body: %s", replay.asString()).isEqualTo(201);
        assertThat(replay.jsonPath().getLong("id")).isEqualTo(bookingId);
        ContractAssertions.assertLocation(replay, "bookings", bookingId);
        assertThat(replay.jsonPath().getMap("$"))
                .as("replay returns the stored original snapshot, not the updated booking")
                .isEqualTo(originalBody);

        // and: no duplicate booking, no extra history event (CREATED + UPDATED only)
        assertThat(bookingIdsForCabin(cabinId)).containsExactly(bookingId);
        ContractAssertions.assertHistory(getHistory(bookingId), bookingId, "CREATED", "UPDATED");

        // and: the stored booking itself remains updated
        Response fetched = given().accept("application/json").when().get("/api/bookings/{id}", bookingId);
        ContractAssertions.assertBookingBody(fetched, bookingId, cabinId, "2031-03-20", "2031-03-22",
                1, "Updated Guest", "0200000009");
    }
}
