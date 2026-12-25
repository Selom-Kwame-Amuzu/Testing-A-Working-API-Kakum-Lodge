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
import java.util.function.Supplier;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * R2 — Overlap detection on POST /api/cabins/{cabinId}/bookings.
 *
 * <p>The BLOCKER proof test is
 * {@link #overlappingBookingIsRejectedWith409AndLeavesOriginalBookingUnchanged()}.</p>
 */
@Epic("Kakum Lodge API")
@Feature("Overlap conflict — proof")
class OverlapConflictTest extends BaseApiTest {

    @Test
    @Story("Overlapping dates for the same cabin")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("PROOF: an overlapping booking is rejected with 409 and leaves the original booking unchanged")
    @Description("R2 proof. Given an existing booking [2031-10-10, 2031-10-14), every overlap shape (identical, "
            + "partial either side, enclosing, contained, same check-in) returns 409 Conflict with the ApiError "
            + "shape and stores nothing. After the blocker is deleted, the last blocked key succeeds (not consumed). "
            + "An adjacent stay starting on the checkout day is accepted.")
    void overlappingBookingIsRejectedWith409AndLeavesOriginalBookingUnchanged() {
        // given: an existing reliable booking on its own cabin
        long cabinId = createCabin("Overlap Proof Cabin", 3, new BigDecimal("700.00"));
        String blockerKey = TestData.newKey();
        String blockerPayload = TestData.reliableBody("2031-10-10", "2031-10-14", 2);

        Response blocker = postReliable(cabinId, blockerKey, blockerPayload);
        assertThat(blocker.statusCode()).as("blocker create body: %s", blocker.asString()).isEqualTo(201);
        long blockerId = blocker.jsonPath().getLong("id");
        Map<String, Object> originalBlockerBody = blocker.jsonPath().getMap("$");
        assertThat(bookingIdsForCabin(cabinId)).containsExactly(blockerId);

        // when (phase 1): every overlap shape with a fresh key and different guest data
        String[][] overlaps = {
                {"2031-10-10", "2031-10-14"}, // identical range
                {"2031-10-12", "2031-10-16"}, // starts inside the existing stay
                {"2031-10-08", "2031-10-12"}, // ends inside the existing stay
                {"2031-10-09", "2031-10-15"}, // encloses the existing stay
                {"2031-10-11", "2031-10-12"}, // one night fully contained
                {"2031-10-10", "2031-10-11"}  // same check-in, shorter
        };
        String lastBlockedKey = null;
        String lastBlockedPayload = null;
        for (int i = 0; i < overlaps.length; i++) {
            String payload = TestData.reliableBody(overlaps[i][0], overlaps[i][1], 2,
                    "Overlap Guest " + (i + 1), "020000010" + (i + 1));
            String key = TestData.newKey();

            // when
            Response conflict = postReliable(cabinId, key, payload);

            // then: 409 with the full ApiError contract and no side effects
            JsonPath error = ContractAssertions.assertApiError(conflict, 409);
            assertThat(error.getString("message")).isEqualTo(
                    "Cabin " + cabinId + " is already booked for the requested dates");
            assertThat(bookingIdsForCabin(cabinId))
                    .as("overlap shape %d must not create a booking", i + 1)
                    .containsExactly(blockerId);

            lastBlockedKey = key;
            lastBlockedPayload = payload;
        }

        // then: the original booking is byte-for-byte the same and has exactly one history event
        Response fetched = given().accept("application/json").when().get("/api/bookings/{id}", blockerId);
        assertThat(fetched.statusCode()).isEqualTo(200);
        assertThat(fetched.jsonPath().getMap("$")).isEqualTo(originalBlockerBody);
        JsonPath history = ContractAssertions.assertHistory(getHistory(blockerId), blockerId, "CREATED");
        assertThat(history.getList("$")).hasSize(1);

        // when (phase 2): the blocker is cancelled and the last blocked request is retried with its original key
        ContractAssertions.assertNoContent(
                given().accept("application/json").when().delete("/api/bookings/{id}", blockerId));
        Response retried = postReliable(cabinId, lastBlockedKey, lastBlockedPayload);

        // then: the failed overlap attempt did not consume the key, so the retry now succeeds
        assertThat(retried.statusCode()).as("retry after blocker deleted: %s", retried.asString()).isEqualTo(201);
        long retriedId = retried.jsonPath().getLong("id");
        ContractAssertions.assertLocation(retried, "bookings", retriedId);
        ContractAssertions.assertBookingBody(retried, retriedId, cabinId, "2031-10-10", "2031-10-11", 2,
                "Overlap Guest 6", "0200000106");

        // when (phase 3): an adjacent stay starting on the old checkout day
        Response adjacent = postReliable(cabinId, TestData.newKey(),
                TestData.reliableBody("2031-10-14", "2031-10-16", 2, "Adjacent Guest", "0200000199"));

        // then: half-open intervals make the adjacent stay legal; the cabin now has exactly two bookings
        assertThat(adjacent.statusCode()).as("adjacent body: %s", adjacent.asString()).isEqualTo(201);
        long adjacentId = adjacent.jsonPath().getLong("id");
        assertThat(bookingIdsForCabin(cabinId)).containsExactlyInAnyOrder(retriedId, adjacentId);
    }

    @Test
    @Story("Concurrent overlapping requests with different keys")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("Two concurrent overlapping requests with different keys yield exactly one 201 and one 409")
    void concurrentDifferentKeysForOverlappingDatesYieldOne201AndOne409() throws Exception {
        for (int iteration = 0; iteration < 5; iteration++) {
            // given: a fresh cabin, two different keys, and the same overlapping dates
            long cabinId = createCabin();
            String key1 = TestData.newKey();
            String key2 = TestData.newKey();
            String payload = TestData.reliableBody("2031-11-01", "2031-11-04", 2);

            List<Supplier<Response>> tasks = List.of(
                    () -> postReliable(cabinId, key1, payload),
                    () -> postReliable(cabinId, key2, payload));

            // when: both requests start together
            List<Response> responses = Concurrency.runTogether(tasks);

            // then: exactly one wins and one conflicts
            assertThat(responses).extracting(Response::statusCode)
                    .as("iteration %d statuses must be one 201 and one 409", iteration)
                    .containsExactlyInAnyOrder(201, 409);

            int winnerIndex = responses.get(0).statusCode() == 201 ? 0 : 1;
            int loserIndex = winnerIndex == 0 ? 1 : 0;
            Response winner = responses.get(winnerIndex);
            Response loser = responses.get(loserIndex);
            long winnerId = winner.jsonPath().getLong("id");
            assertThat(winner.jsonPath().getLong("cabinId")).isEqualTo(cabinId);
            ContractAssertions.assertLocation(winner, "bookings", winnerId);

            JsonPath conflict = ContractAssertions.assertApiError(loser, 409);
            ContractAssertions.assertMessageContains(conflict, "already booked");

            // then: only the winner's booking exists, with one CREATED history event
            assertThat(bookingIdsForCabin(cabinId)).as("iteration %d must store only the winner", iteration)
                    .containsExactly(winnerId);
            ContractAssertions.assertHistory(getHistory(winnerId), winnerId, "CREATED");

            // and: the loser's key was not consumed — it can be reused for a non-overlapping stay
            String loserKey = loserIndex == 0 ? key1 : key2;
            Response loserKeyReused = postReliable(cabinId, loserKey,
                    TestData.reliableBody("2031-11-10", "2031-11-12", 2, "Second Stay", "0200000177"));
            assertThat(loserKeyReused.statusCode())
                    .as("loser key reused for non-overlapping dates: %s", loserKeyReused.asString())
                    .isEqualTo(201);
            assertThat(bookingIdsForCabin(cabinId))
                    .containsExactlyInAnyOrder(winnerId, loserKeyReused.jsonPath().getLong("id"));
        }
    }

    @Test
    @Story("Overlap against a legacy-created booking")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("A reliable create is rejected with 409 when the clash is a booking created by the legacy endpoint")
    void overlapIsRejectedEvenWhenBlockingBookingCameFromLegacyEndpoint() {
        // given: the blocking booking was created through POST /api/bookings
        long cabinId = createCabin();
        long legacyId = createLegacyBooking(cabinId, "2031-12-01", "2031-12-04", 2,
                TestData.GUEST_NAME, TestData.PHONE);

        // when: a reliable create overlaps it
        Response response = postReliable(cabinId, TestData.newKey(),
                TestData.reliableBody("2031-12-03", "2031-12-06", 2));

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 409);
        assertThat(error.getString("message")).isEqualTo(
                "Cabin " + cabinId + " is already booked for the requested dates");
        assertThat(bookingIdsForCabin(cabinId)).containsExactly(legacyId);
    }

    @Test
    @Story("Overlap regardless of guest details")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Conflict detection depends only on cabin and dates, not on guest count, name, or phone")
    void overlapBlocksAcrossDifferentGuestCountsAndNames() {
        // given
        long cabinId = createCabin();
        long existingId = createReliableBooking(cabinId, TestData.newKey(),
                "2032-01-05", "2032-01-08", 3, "First Guest", "0200000111");

        // when: different guests (count, name, phone), overlapping dates
        Response response = postReliable(cabinId, TestData.newKey(),
                TestData.reliableBody("2032-01-07", "2032-01-09", 1, "Second Guest", "0200000222"));

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 409);
        ContractAssertions.assertMessageContains(error, "already booked");
        assertThat(bookingIdsForCabin(cabinId)).containsExactly(existingId);
    }
}
