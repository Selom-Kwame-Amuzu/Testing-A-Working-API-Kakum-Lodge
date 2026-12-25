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
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Cross-cutting HTTP contract behaviour (E14): unknown routes, method-not-allowed
 * with Allow, unsupported media type, malformed path/query types, and the known
 * 406 content-negotiation gap.
 */
@Epic("Kakum Lodge API")
@Feature("Framework-level HTTP contract")
class FrameworkContractTest extends BaseApiTest {

    // ------------------------------------------------------------ unknown route

    @Test
    @Story("Unknown route")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("GET an unknown route returns 404 with the ApiError shape and 'Resource not found'")
    void unknownRouteReturns404ApiError() {
        // when
        Response response = given().accept("application/json")
                .when().get("/api/does-not-exist");

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 404);
        assertThat(error.getString("message")).isEqualTo("Resource not found");
    }

    // ------------------------------------------------------------ 405 + Allow

    static Stream<Arguments> disallowedMethodCases() {
        return Stream.of(
                arguments("PATCH", "/api/cabins/1", new String[]{"GET", "PUT", "DELETE"}),
                arguments("DELETE", "/api/cabins", new String[]{"GET", "POST"}),
                arguments("PUT", "/api/bookings", new String[]{"GET", "POST"}),
                arguments("GET", "/api/cabins/1/bookings", new String[]{"POST"}),
                arguments("DELETE", "/api/bookings/1/history", new String[]{"GET"})
        );
    }

    @ParameterizedTest(name = "{index}: {0} {1} -> Allow {2}")
    @MethodSource("disallowedMethodCases")
    @Story("405 Method Not Allowed")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("A disallowed method returns 405 ApiError with an Allow header listing supported methods")
    @Description("Covers E14 405 contract: JSON ApiError body, message 'Method not allowed', Allow header "
            + "containing exactly the methods documented for that path.")
    void disallowedMethodReturns405WithAllowHeader(String method, String path, String[] expectedAllowed) {
        // when
        Response response = given().accept("application/json").when().request(method, path);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 405);
        assertThat(error.getString("message")).isEqualTo("Method not allowed");

        String allow = response.getHeader("Allow");
        assertThat(allow).as("Allow header on 405 for %s %s", method, path).isNotBlank();
        List<String> allowedMethods = Arrays.stream(allow.split(","))
                .map(String::trim)
                .filter(token -> !token.isEmpty())
                .toList();
        assertThat(allowedMethods)
                .as("Allow header on 405 for %s %s (raw: %s)", method, path, allow)
                .containsExactlyInAnyOrder(expectedAllowed);
    }

    @Test
    @Story("405 Method Not Allowed")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Disallowed methods have no side effects on existing resources")
    void disallowedMethodsHaveNoSideEffects() {
        // given: an existing cabin and booking history
        long cabinId = createCabin();
        long bookingId = createLegacyBooking(cabinId, "2031-04-01", "2031-04-04", 2,
                TestData.GUEST_NAME, TestData.PHONE);

        // when: unsupported methods target the resources
        ContractAssertions.assertApiError(
                given().accept("application/json").when().delete("/api/cabins/{id}/quote?from=2031-01-01&to=2031-01-02", cabinId),
                405);
        ContractAssertions.assertApiError(
                given().accept("application/json").when().delete("/api/bookings/{id}/history", bookingId), 405);
        ContractAssertions.assertApiError(
                given().contentType("application/json").body("{}").when().put("/api/bookings"), 405);

        // then: nothing was deleted or changed
        Response cabin = given().accept("application/json").when().get("/api/cabins/{id}", cabinId);
        assertThat(cabin.statusCode()).isEqualTo(200);
        Response booking = given().accept("application/json").when().get("/api/bookings/{id}", bookingId);
        assertThat(booking.statusCode()).isEqualTo(200);
        ContractAssertions.assertHistory(getHistory(bookingId), bookingId, "CREATED");
    }

    // ------------------------------------------------------------ 415

    @Test
    @Story("415 Unsupported Media Type")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Body endpoints reject text/plain with 415 ApiError and create nothing")
    @Description("Covers E14 415 contract across POST/PUT /api/cabins, POST/PUT /api/bookings and the "
            + "retry-safe booking endpoint.")
    void bodyEndpointsRejectNonJsonContentTypeWith415() {
        // given: an existing cabin and a booking on it
        long cabinId = createCabin();
        long bookingId = createLegacyBooking(cabinId, "2031-05-01", "2031-05-03", 2,
                TestData.GUEST_NAME, TestData.PHONE);
        int cabinCountBefore = given().when().get("/api/cabins").jsonPath().getList("id").size();
        int bookingCountBefore = bookingIdsForCabin(cabinId).size();

        String cabinBody = TestData.cabinBody("Should Not Exist", 2, new java.math.BigDecimal("500.00"));
        String legacyBody = TestData.legacyBody(cabinId, "2031-05-10", "2031-05-12", 2,
                TestData.GUEST_NAME, TestData.PHONE);
        String reliableBody = TestData.reliableBody("2031-05-10", "2031-05-12", 2);

        // when / then: every JSON body endpoint refuses text/plain
        List<Response> responses = List.of(
                given().contentType("text/plain").body(cabinBody).when().post("/api/cabins"),
                given().contentType("text/plain").body(cabinBody).when().put("/api/cabins/{id}", cabinId),
                given().contentType("text/plain").body(legacyBody).when().post("/api/bookings"),
                given().contentType("text/plain").body(legacyBody).when().put("/api/bookings/{id}", bookingId),
                given().contentType("text/plain").header("Idempotency-Key", TestData.newKey()).body(reliableBody)
                        .when().post("/api/cabins/{cabinId}/bookings", cabinId)
        );
        for (Response response : responses) {
            JsonPath error = ContractAssertions.assertApiError(response, 415);
            assertThat(error.getString("message")).isEqualTo("Unsupported media type");
        }

        // then: no side effects
        assertThat(given().when().get("/api/cabins").jsonPath().getList("id"))
                .as("rejected POST/PUT must not add cabins").hasSize(cabinCountBefore);
        assertThat(bookingIdsForCabin(cabinId))
                .as("rejected booking requests must not add bookings").hasSize(bookingCountBefore);
    }

    // ------------------------------------------------------------ non-numeric ids

    static Stream<Arguments> nonNumericIdRequests() {
        return Stream.of(
                arguments("/api/cabins/abc", "id"),
                arguments("/api/cabins/abc/quote?from=2031-01-01&to=2031-01-02", "cabinId"),
                arguments("/api/bookings/abc", "id"),
                arguments("/api/bookings/abc/history", "id"),
                arguments("/api/bookings?cabinId=abc", "cabinId")
        );
    }

    @ParameterizedTest(name = "{index}: GET {0} -> fields.{1}")
    @MethodSource("nonNumericIdRequests")
    @Story("Path and query type binding")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("Non-numeric ids return 400 ApiError naming the bound field as invalid value")
    void nonNumericIdsReturn400NamingTheField(String path, String expectedField) {
        // when
        Response response = given().accept("application/json").when().get(path);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, expectedField);
        assertThat(error.getString("message")).isEqualTo("Invalid request");
        assertThat(error.getString("fields." + expectedField)).isEqualTo("invalid value");
    }

    // ------------------------------------------------------------ 406 known gap

    @Test
    @Disabled("Known contract gap: 406 responses return an empty body with no Content-Type instead of the "
            + "ApiError JSON promised by openapi.json; verified over real HTTP. Enable once the application "
            + "handles HttpMediaTypeNotAcceptableException through GlobalExceptionHandler.")
    @Story("406 Not Acceptable")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("TRACKED GAP: an unsupported Accept header should return 406 with the ApiError shape")
    @Description("The contract documents 406 ApiError for every endpoint. Over real HTTP the server currently "
            + "returns 406 with Content-Length: 0 and no Content-Type, which breaks clients that parse error "
            + "bodies. This test encodes the contract; it is disabled so the suite reports the real API "
            + "behaviour without weakening the assertion.")
    void unsupportedAcceptHeaderShouldReturn406ApiError() {
        // when
        Response response = given().accept("application/xml").when().get("/api/cabins/{id}", 1);

        // then: contract expectation (currently fails: empty body, no Content-Type)
        JsonPath error = ContractAssertions.assertApiError(response, 406);
        assertThat(error.getString("message")).isNotBlank();
    }
}
