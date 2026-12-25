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
import static org.junit.jupiter.params.provider.Arguments.arguments;

@Epic("Kakum Lodge API")
@Feature("Cabins")
class CabinsApiTest extends BaseApiTest {

    @Test
    @Story("GET /api/cabins")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("GET /api/cabins returns cabins ordered by id, including the seed cabins")
    @Description("Covers E1: 200, CabinResponse[] schema, ascending ids, exact seed cabin fields.")
    void listCabinsReturnsOrderedCabinArray() {
        // when
        Response response = given().accept("application/json").when().get("/api/cabins");

        // then
        assertThat(response.statusCode()).as("body: %s", response.asString()).isEqualTo(200);
        ContractAssertions.assertJsonResponse(response);
        ContractAssertions.assertMatchesSchema(response, "CabinResponseList");

        List<Long> ids = cabinIds(response);
        assertThat(ids).as("cabin ids").isSorted().doesNotHaveDuplicates().contains(1L, 2L, 3L);

        List<Map<String, Object>> cabins = response.jsonPath().getList("$");
        assertSeedCabin(cabins, 1, "Canopy", 2, 650.00);
        assertSeedCabin(cabins, 2, "Riverside", 4, 900.00);
        assertSeedCabin(cabins, 3, "Forest Family", 6, 1200.00);
    }

    @Test
    @Story("GET /api/cabins/{id}")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("GET /api/cabins/{id} returns the matching CabinResponse")
    void getCabinByIdReturnsMatchingCabin() {
        // when
        Response response = given().accept("application/json").when().get("/api/cabins/{id}", 1);

        // then
        assertThat(response.statusCode()).as("body: %s", response.asString()).isEqualTo(200);
        ContractAssertions.assertCabinBody(response, 1, "Canopy", 2, 650.00);
    }

    @Test
    @Story("GET /api/cabins/{id}")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("GET an unknown cabin returns 404 with the ApiError shape")
    void getUnknownCabinReturns404ApiError() {
        // when
        Response response = given().accept("application/json").when().get("/api/cabins/{id}", 999999);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 404);
        ContractAssertions.assertMessageContains(error, "cabin 999999", "not found");
    }

    @Test
    @Story("GET /api/cabins/{id}")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("GET a cabin with a non-numeric id returns 400 with fields.id")
    void getCabinWithNonNumericIdReturns400() {
        // when
        Response response = given().accept("application/json").when().get("/api/cabins/{id}", "abc");

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, "id");
        assertThat(error.getString("message")).isEqualTo("Invalid request");
    }

    @Test
    @Story("POST /api/cabins")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("POST /api/cabins returns 201, a valid Location header, and persists the cabin")
    @Description("Covers E3: Location resolves to /api/cabins/{id}, body echoes input, follows via GET.")
    void createCabinReturns201LocationAndPersists() {
        // given
        String body = TestData.cabinBody("Test Canopy", 3, new BigDecimal("750.50"));

        // when
        Response response = given().contentType("application/json").accept("application/json")
                .body(body).when().post("/api/cabins");

        // then
        assertThat(response.statusCode()).as("body: %s", response.asString()).isEqualTo(201);
        long id = response.jsonPath().getLong("id");
        trackCabin(id);
        assertThat(id).isPositive();
        String locationPath = ContractAssertions.assertLocation(response, "cabins", id);
        ContractAssertions.assertCabinBody(response, id, "Test Canopy", 3, 750.50);

        Response fetched = followLocationPath(locationPath);
        assertThat(fetched.statusCode()).isEqualTo(200);
        ContractAssertions.assertCabinBody(fetched, id, "Test Canopy", 3, 750.50);

        Response list = given().accept("application/json").when().get("/api/cabins");
        assertThat(cabinIds(list)).contains(id);
    }

    static Stream<Arguments> missingFieldCabinBodies() {
        // `sleeps` is a primitive int, so Jackson rejects a body that omits it
        // before Bean Validation runs and reports only fields.sleeps.
        return Stream.of(
                arguments("{}", new String[]{"sleeps"}),
                arguments("{\"sleeps\":2,\"nightlyRate\":100}", new String[]{"name"}),
                arguments("{\"name\":\"X\",\"sleeps\":2}", new String[]{"nightlyRate"}),
                arguments("{\"name\":\"X\",\"nightlyRate\":100}", new String[]{"sleeps"})
        );
    }

    @ParameterizedTest(name = "{index}: body {0} -> fields {1}")
    @MethodSource("missingFieldCabinBodies")
    @Story("POST /api/cabins")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("POST /api/cabins with missing fields returns 400 with field-level detail")
    void createCabinWithMissingFieldsReturns400(String body, String[] expectedFields) {
        // given
        int before = given().when().get("/api/cabins").jsonPath().getList("id").size();

        // when
        Response response = given().contentType("application/json").body(body).when().post("/api/cabins");

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, expectedFields);
        assertThat(error.getString("message")).isEqualTo("Invalid request");
        assertThat(given().when().get("/api/cabins").jsonPath().getList("id"))
                .as("no cabin should be created by a rejected request").hasSize(before);
    }

    static Stream<Arguments> invalidFieldCabinBodies() {
        return Stream.of(
                arguments(TestData.cabinBody("   ", 2, BigDecimal.TEN), "name"),
                arguments(TestData.cabinBody("x".repeat(101), 2, BigDecimal.TEN), "name"),
                arguments(TestData.cabinBody("Bad Rate", 2, new BigDecimal("-1.00")), "nightlyRate"),
                arguments(TestData.cabinBody("No Sleeps", 0, BigDecimal.TEN), "sleeps")
        );
    }

    @ParameterizedTest(name = "{index}: invalid {1}")
    @MethodSource("invalidFieldCabinBodies")
    @Story("POST /api/cabins")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("POST /api/cabins with invalid field values returns 400 naming the field")
    void createCabinWithInvalidFieldValuesReturns400(String body, String expectedField) {
        // when
        Response response = given().contentType("application/json").body(body).when().post("/api/cabins");

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, expectedField);
        assertThat(error.getString("message")).isEqualTo("Invalid request");
    }

    static Stream<Arguments> malformedCabinBodies() {
        return Stream.of(
                arguments("{", new String[]{}),
                arguments("{\"name\":\"X\",\"sleeps\":2,\"nightlyRate\":\"free\"}", new String[]{"nightlyRate"})
        );
    }

    @ParameterizedTest(name = "{index}: body {0}")
    @MethodSource("malformedCabinBodies")
    @Story("POST /api/cabins")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("POST /api/cabins with malformed or wrong-typed JSON returns 400 ApiError")
    void createCabinWithMalformedOrWrongTypedJsonReturns400(String body, String[] expectedFields) {
        // when
        Response response = given().contentType("application/json").body(body).when().post("/api/cabins");

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 400, expectedFields);
        assertThat(error.getString("message")).isEqualTo("Invalid request");
        if (expectedFields.length > 0) {
            assertThat(error.getString("fields." + expectedFields[0])).isEqualTo("invalid value");
        }
    }

    @Test
    @Story("POST /api/cabins")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("POST /api/cabins with a non-JSON content type returns 415 ApiError")
    void createCabinWithNonJsonContentTypeReturns415() {
        // when
        Response response = given().contentType("text/plain").body("name=Test")
                .when().post("/api/cabins");

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 415);
        assertThat(error.getString("message")).isEqualTo("Unsupported media type");
    }

    @Test
    @Story("PUT /api/cabins/{id}")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("PUT /api/cabins/{id} returns 200 with the updated cabin and persists it")
    void updateCabinReturns200AndPersists() {
        // given
        long id = createCabin("Original Cabin", 2, new BigDecimal("600.00"));
        String body = TestData.cabinBody("Renamed Cabin", 4, new BigDecimal("800.00"));

        // when
        Response response = given().contentType("application/json").accept("application/json")
                .body(body).when().put("/api/cabins/{id}", id);

        // then
        assertThat(response.statusCode()).as("body: %s", response.asString()).isEqualTo(200);
        ContractAssertions.assertCabinBody(response, id, "Renamed Cabin", 4, 800.00);

        Response fetched = given().accept("application/json").when().get("/api/cabins/{id}", id);
        assertThat(fetched.statusCode()).isEqualTo(200);
        ContractAssertions.assertCabinBody(fetched, id, "Renamed Cabin", 4, 800.00);
    }

    @Test
    @Story("PUT /api/cabins/{id}")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("PUT an unknown cabin returns 404 ApiError")
    void updateUnknownCabinReturns404ApiError() {
        // given
        String body = TestData.cabinBody("Nowhere", 2, BigDecimal.TEN);

        // when
        Response response = given().contentType("application/json").body(body)
                .when().put("/api/cabins/{id}", 999999);

        // then
        JsonPath error = ContractAssertions.assertApiError(response, 404);
        ContractAssertions.assertMessageContains(error, "cabin 999999", "not found");
    }

    @Test
    @Story("PUT /api/cabins/{id}")
    @Severity(SeverityLevel.CRITICAL)
    @DisplayName("PUT /api/cabins/{id} with invalid input returns 400 and leaves the cabin unchanged")
    void updateCabinWithInvalidInputReturns400() {
        // given
        long id = createCabin("Stable Cabin", 2, new BigDecimal("600.00"));

        // when: blank name
        Response blankName = given().contentType("application/json")
                .body(TestData.cabinBody("   ", 2, new BigDecimal("600.00")))
                .when().put("/api/cabins/{id}", id);
        // then
        ContractAssertions.assertApiError(blankName, 400, "name");

        // when: negative rate
        Response negativeRate = given().contentType("application/json")
                .body(TestData.cabinBody("Stable Cabin", 2, new BigDecimal("-5.00")))
                .when().put("/api/cabins/{id}", id);
        // then
        ContractAssertions.assertApiError(negativeRate, 400, "nightlyRate");

        // when: non-numeric id
        Response nonNumericId = given().contentType("application/json")
                .body(TestData.cabinBody("Stable Cabin", 2, new BigDecimal("600.00")))
                .when().put("/api/cabins/{id}", "abc");
        // then
        ContractAssertions.assertApiError(nonNumericId, 400, "id");

        // and: the cabin is unchanged
        Response fetched = given().accept("application/json").when().get("/api/cabins/{id}", id);
        ContractAssertions.assertCabinBody(fetched, id, "Stable Cabin", 2, 600.00);
    }

    @Test
    @Story("PUT /api/cabins/{id}")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("PUT /api/cabins/{id} with a non-JSON content type returns 415 ApiError")
    void updateCabinWithNonJsonContentTypeReturns415() {
        // given
        long id = createCabin();

        // when
        Response response = given().contentType("text/plain").body("name=X")
                .when().put("/api/cabins/{id}", id);

        // then
        ContractAssertions.assertApiError(response, 415);
    }

    @Test
    @Story("DELETE /api/cabins/{id}")
    @Severity(SeverityLevel.BLOCKER)
    @DisplayName("DELETE /api/cabins/{id} returns 204, removes the cabin, and a repeat delete returns 404")
    void deleteCabinReturns204AndRemovesResource() {
        // given
        long id = createCabin();

        // when
        Response response = given().accept("application/json").when().delete("/api/cabins/{id}", id);

        // then
        ContractAssertions.assertNoContent(response);

        Response fetched = given().accept("application/json").when().get("/api/cabins/{id}", id);
        ContractAssertions.assertApiError(fetched, 404);

        Response secondDelete = given().accept("application/json").when().delete("/api/cabins/{id}", id);
        ContractAssertions.assertApiError(secondDelete, 404);

        Response list = given().accept("application/json").when().get("/api/cabins");
        assertThat(cabinIds(list)).doesNotContain(id);
    }

    @Test
    @Story("DELETE /api/cabins/{id}")
    @Severity(SeverityLevel.NORMAL)
    @DisplayName("DELETE unknown or non-numeric cabin ids return 404 and 400 ApiError")
    void deleteUnknownOrNonNumericCabinReturns400Or404() {
        // when
        Response unknown = given().accept("application/json").when().delete("/api/cabins/{id}", 999999);
        // then
        ContractAssertions.assertApiError(unknown, 404);

        // when
        Response nonNumeric = given().accept("application/json").when().delete("/api/cabins/{id}", "abc");
        // then
        ContractAssertions.assertApiError(nonNumeric, 400, "id");
    }

    private static void assertSeedCabin(List<Map<String, Object>> cabins, long id, String name,
                                        int sleeps, double rate) {
        Map<String, Object> cabin = cabins.stream()
                .filter(c -> ((Number) c.get("id")).longValue() == id)
                .findFirst()
                .orElseThrow(() -> new AssertionError("Seed cabin " + id + " should be present"));
        assertThat(cabin.get("name")).as("cabin %d name", id).isEqualTo(name);
        assertThat(((Number) cabin.get("sleeps")).intValue()).as("cabin %d sleeps", id).isEqualTo(sleeps);
        assertThat(((Number) cabin.get("nightlyRate")).doubleValue())
                .as("cabin %d nightlyRate", id).isCloseTo(rate, org.assertj.core.api.Assertions.within(0.001));
    }
}
