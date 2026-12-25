package com.kakum.lodge.api;

import com.kakum.lodge.api.support.BaseApiTest;
import com.kakum.lodge.api.support.ContractAssertions;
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
import java.util.stream.Stream;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Covers the pricing quote endpoint (E13): GET /api/cabins/{cabinId}/quote.
 *
 * <p>A quote is a pure read: it never creates or changes a booking, and the
 * same 90-night maximum and date ordering rules as reliable booking apply.</p>
 */
@Epic("Kakum Lodge API")
@Feature("Price quotes")
class QuoteApiTest extends BaseApiTest {

    // ------------------------------------------------------------ happy paths

    @Test
    @Story("GET /api/cabins/{cabinId}/quote")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("GET a 3-night quote for seed cabin 3 returns the full nightly rate breakdown and creates no booking")
    @Description("Covers E13 happy path: 200, PriceQuoteResponse schema, nights/total rates, and proves the quote "
            + "endpoint has no booking side effect by comparing the cabin's bookings before and after.")
    void quoteForSeedCabinReturnsNightlyBreakdownAndHasNoSideEffects() {
        // given
        List<Long> bookingsBefore = bookingIdsForCabin(3);

        // when
        Response response = given().accept("application/json")
                .when().get("/api/cabins/{cabinId}/quote?from=2027-01-08&to=2027-01-11", 3);

        // then
        ContractAssertions.assertQuoteBody(response, 3, "2027-01-08", "2027-01-11", 1200.00);
        JsonPath quote = response.jsonPath();
        assertThat(quote.getInt("nights")).isEqualTo(3);
        assertThat(quote.getDouble("total")).isEqualTo(3600.00);
        assertThat(quote.getList("nightlyRates")).hasSize(3);

        assertThat(bookingIdsForCabin(3))
                .as("a quote must never create bookings")
                .containsExactlyElementsOf(bookingsBefore);
    }

    @Test
    @Story("GET /api/cabins/{cabinId}/quote")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("GET a quote for seed cabin 1 uses that cabin's nightly rate")
    void quoteForSeedCabinOneUsesItsOwnRate() {
        // when
        Response response = given().accept("application/json")
                .when().get("/api/cabins/{cabinId}/quote?from=2031-02-01&to=2031-02-04", 1);

        // then
        ContractAssertions.assertQuoteBody(response, 1, "2031-02-01", "2031-02-04", 650.00);
        assertThat(response.jsonPath().getDouble("total")).isEqualTo(1950.00);
    }

    @Test
    @Story("GET /api/cabins/{cabinId}/quote")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("GET a quote for a newly created cabin reflects its stored nightly rate")
    void quoteForCreatedCabinReflectsItsRate() {
        // given
        long cabinId = createCabin("Quoted Cabin", 4, new BigDecimal("725.50"));

        // when
        Response response = given().accept("application/json")
                .when().get("/api/cabins/{cabinId}/quote?from=2031-09-28&to=2031-10-02", cabinId);

        // then: 4 nights across a month boundary, Ama's test rate
        ContractAssertions.assertQuoteBody(response, cabinId, "2031-09-28", "2031-10-02", 725.50);
        assertThat(response.jsonPath().getDouble("total")).isEqualTo(2902.00);
    }

    @Test
    @Story("GET /api/cabins/{cabinId}/quote")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("A quote for exactly 90 nights is accepted and prices every night")
    void quoteForExactly90NightsIsAccepted() {
        // when: 2031-01-01 -> 2031-04-01 is 90 nights
        Response response = given().accept("application/json")
                .when().get("/api/cabins/{cabinId}/quote?from=2031-01-01&to=2031-04-01", 2);

        // then
        ContractAssertions.assertQuoteBody(response, 2, "2031-01-01", "2031-04-01", 900.00);
        JsonPath quote = response.jsonPath();
        assertThat(quote.getInt("nights")).isEqualTo(90);
        assertThat(quote.getDouble("total")).isEqualTo(81000.00);
        assertThat(quote.getList("nightlyRates")).hasSize(90);
        assertThat(quote.getString("nightlyRates[89].date")).isEqualTo("2031-03-31");
    }

    // ------------------------------------------------------------ not found

    @Test
    @Story("GET /api/cabins/{cabinId}/quote")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("GET a quote for an unknown cabin returns 404 ApiError")
    void quoteForUnknownCabinReturns404() {
        // when
        Response response = given().accept("application/json")
                .when().get("/api/cabins/{cabinId}/quote?from=2031-01-01&to=2031-01-02", 999999);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 404);
        ContractAssertions.assertMessageContains(error, "cabin 999999", "not found");
    }

    // ------------------------------------------------------------ validation

    @Test
    @Story("Validation")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Quote without from/to returns 400 naming both missing parameters")
    void quoteWithoutDatesReturns400NamingBothParameters() {
        // when
        Response response = given().accept("application/json")
                .when().get("/api/cabins/{cabinId}/quote", 1);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, "from", "to");
        assertThat(error.getString("message")).isEqualTo("Invalid stay dates");
        assertThat(error.getString("fields.from")).isEqualTo("must not be null");
        assertThat(error.getString("fields.to")).isEqualTo("must not be null");
    }

    @Test
    @Story("Validation")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Quote missing only from or only to returns 400 naming the absent parameter")
    void quoteWithOneMissingDateReturns400NamingThatParameter() {
        // when: missing `to`
        Response missingTo = given().accept("application/json")
                .when().get("/api/cabins/{cabinId}/quote?from=2031-01-01", 1);
        // then
        JsonPath toError = ContractAssertions.assertApiError(missingTo, 400, "to");
        assertThat(toError.getString("message")).isEqualTo("Invalid stay dates");
        assertThat(toError.getString("fields.to")).isEqualTo("must not be null");

        // when: missing `from`
        Response missingFrom = given().accept("application/json")
                .when().get("/api/cabins/{cabinId}/quote?to=2031-01-02", 1);
        // then
        JsonPath fromError = ContractAssertions.assertApiError(missingFrom, 400, "from");
        assertThat(fromError.getString("message")).isEqualTo("Invalid stay dates");
        assertThat(fromError.getString("fields.from")).isEqualTo("must not be null");
    }

    static Stream<Arguments> malformedDateQueries() {
        return Stream.of(
                arguments("from=not-a-date&to=2031-01-02", "from"),
                arguments("from=2031-01-01&to=2031-02-30", "to"),
                arguments("from=01-01-2031&to=02-01-2031", "from"),
                arguments("from=2031-13-01&to=2031-12-02", "from")
        );
    }

    @ParameterizedTest(name = "{index}: query {0} -> field {1}")
    @MethodSource("malformedDateQueries")
    @Story("Validation")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Quote with a malformed date returns 400 with the parameter named as invalid value")
    void quoteWithMalformedDateReturns400(String query, String expectedField) {
        // when
        Response response = given().accept("application/json")
                .when().get("/api/cabins/{cabinId}/quote?" + query, 1);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, expectedField);
        assertThat(error.getString("message")).isEqualTo("Invalid request");
        assertThat(error.getString("fields." + expectedField)).isEqualTo("invalid value");
    }

    static Stream<Arguments> nonAscendingDateRanges() {
        return Stream.of(
                arguments("2031-01-01", "2031-01-01"),
                arguments("2031-01-05", "2031-01-04"),
                arguments("2031-03-01", "2031-02-28")
        );
    }

    @ParameterizedTest(name = "{index}: from {0} to {1}")
    @MethodSource("nonAscendingDateRanges")
    @Story("Validation")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Quote where to is not after from returns 400 with fields.to")
    void quoteWithToNotAfterFromReturns400(String from, String to) {
        // when
        Response response = given().accept("application/json")
                .when().get("/api/cabins/{cabinId}/quote?from={from}&to={to}", 1, from, to);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, "to");
        assertThat(error.getString("message")).isEqualTo("Check-out must be after check-in");
        assertThat(error.getString("fields.to")).isEqualTo("must be after check-in");
    }

    @Test
    @Story("Validation")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Quote for 91 nights returns 400 with fields.to naming the 90-night limit")
    void quoteForMoreThan90NightsReturns400() {
        // when: 2031-01-01 -> 2031-04-02 is 91 nights
        Response response = given().accept("application/json")
                .when().get("/api/cabins/{cabinId}/quote?from=2031-01-01&to=2031-04-02", 1);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, "to");
        assertThat(error.getString("message")).isEqualTo("Stay exceeds the maximum length");
        ContractAssertions.assertFieldContains(error, "to", "90", "nights");
    }

    @Test
    @Story("Validation")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("Quote with a non-numeric cabinId returns 400 with fields.cabinId")
    void quoteWithNonNumericCabinIdReturns400() {
        // when
        Response response = given().accept("application/json")
                .when().get("/api/cabins/{cabinId}/quote?from=2031-01-01&to=2031-01-02", "abc");

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, "cabinId");
        assertThat(error.getString("message")).isEqualTo("Invalid request");
        assertThat(error.getString("fields.cabinId")).isEqualTo("invalid value");
    }
}
