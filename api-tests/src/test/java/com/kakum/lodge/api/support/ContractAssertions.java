package com.kakum.lodge.api.support;

import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static io.restassured.module.jsv.JsonSchemaValidator.matchesJsonSchemaInClasspath;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Reusable assertions that encode the OpenAPI contract for every response.
 *
 * <p>Body checks are deliberately two-layered: (1) JSON Schema validation
 * against the pinned OpenAPI component schema, which checks required fields,
 * types, formats and enums while allowing additional properties; and (2)
 * explicit value assertions on contract fields. The suite never asserts on the
 * exact set of keys or compares raw JSON text, so additive fields (for example
 * seasonal pricing) do not break unrelated tests.</p>
 */
public final class ContractAssertions {

    private ContractAssertions() {
    }

    // ---------------------------------------------------------------- schemas

    public static void assertMatchesSchema(Response response, String schemaName) {
        response.then().body(matchesJsonSchemaInClasspath("schemas/" + schemaName + ".schema.json"));
    }

    public static void assertJsonResponse(Response response) {
        String contentType = response.contentType();
        assertThat(contentType)
                .as("Content-Type header (body: %s)", response.asString())
                .isNotNull()
                .startsWith("application/json");
    }

    // ---------------------------------------------------------------- errors

    /**
     * Asserts the full {@code ApiError} contract: status code, JSON content
     * type, schema, recent ISO-8601 timestamp, status/reason consistency,
     * non-blank message, and exact field-key set with non-blank string values.
     *
     * @return the parsed error body for optional message/field keyword checks
     */
    public static JsonPath assertApiError(Response response, int expectedStatus, String... expectedFieldKeys) {
        assertThat(response.statusCode())
                .as("HTTP status (body: %s)", response.asString())
                .isEqualTo(expectedStatus);
        assertJsonResponse(response);
        assertMatchesSchema(response, "ApiError");

        JsonPath json = response.jsonPath();
        String timestampText = json.getString("timestamp");
        assertThat(timestampText).as("ApiError.timestamp").isNotBlank();
        Instant timestamp;
        try {
            timestamp = Instant.parse(timestampText);
        } catch (RuntimeException ex) {
            throw new AssertionError("ApiError.timestamp is not an ISO-8601 instant: " + timestampText, ex);
        }
        assertThat(Duration.between(timestamp, Instant.now()).abs())
                .as("ApiError.timestamp should be generated at request time, not hard-coded")
                .isLessThan(Duration.ofMinutes(5));

        assertThat(json.getInt("status")).as("ApiError.status").isEqualTo(expectedStatus);
        assertThat(json.getString("error")).as("ApiError.error").isEqualTo(reasonPhrase(expectedStatus));
        assertThat(json.getString("message")).as("ApiError.message").isNotBlank();

        Map<String, Object> fields = json.getMap("fields");
        assertThat(fields).as("ApiError.fields object").isNotNull();
        assertThat(fields.keySet())
                .as("ApiError.fields key set")
                .containsExactlyInAnyOrder(expectedFieldKeys);
        for (Map.Entry<String, Object> entry : fields.entrySet()) {
            assertThat(entry.getValue())
                    .as("ApiError.fields[%s] must be a non-blank string", entry.getKey())
                    .isInstanceOf(String.class);
            assertThat((String) entry.getValue())
                    .as("ApiError.fields[%s]", entry.getKey())
                    .isNotBlank();
        }
        return json;
    }

    public static void assertMessageContains(JsonPath error, String... expectedSubstrings) {
        String message = error.getString("message").toLowerCase();
        for (String expected : expectedSubstrings) {
            assertThat(message)
                    .as("ApiError.message should contain '%s' (was: %s)", expected, error.getString("message"))
                    .contains(expected.toLowerCase());
        }
    }

    public static void assertFieldContains(JsonPath error, String field, String... expectedSubstrings) {
        String value = error.getString("fields." + field);
        assertThat(value).as("ApiError.fields.%s", field).isNotNull();
        for (String expected : expectedSubstrings) {
            assertThat(value.toLowerCase())
                    .as("ApiError.fields.%s should contain '%s' (was: %s)", field, expected, value)
                    .contains(expected.toLowerCase());
        }
    }

    public static String reasonPhrase(int status) {
        return switch (status) {
            case 400 -> "Bad Request";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 406 -> "Not Acceptable";
            case 409 -> "Conflict";
            case 415 -> "Unsupported Media Type";
            case 500 -> "Internal Server Error";
            default -> throw new IllegalArgumentException("No reason phrase mapped for status " + status);
        };
    }

    // ---------------------------------------------------------------- headers

    /**
     * Asserts a 201 Created {@code Location} header points at
     * {@code /api/<collection>/<id>} for the id in the response body.
     *
     * @return the Location path (host/port independent, so it works locally and in Docker/CI)
     */
    public static String assertLocation(Response response, String collection, long expectedId) {
        String location = response.getHeader("Location");
        assertThat(location).as("Location header on 201 Created").isNotBlank();
        URI uri = URI.create(location);
        String expectedPath = "/api/" + collection + "/" + expectedId;
        assertThat(uri.getPath())
                .as("Location path should be %s (was: %s)", expectedPath, location)
                .isEqualTo(expectedPath);
        return expectedPath;
    }

    public static void assertNoContent(Response response) {
        assertThat(response.statusCode()).as("HTTP status (body: %s)", response.asString()).isEqualTo(204);
        assertThat(response.asString()).as("204 response must have an empty body").isEmpty();
    }

    // ---------------------------------------------------------------- payloads

    public static void assertCabinBody(Response response, long id, String name, int sleeps, double nightlyRate) {
        assertJsonResponse(response);
        assertMatchesSchema(response, "CabinResponse");
        JsonPath json = response.jsonPath();
        assertThat(json.getLong("id")).as("CabinResponse.id").isEqualTo(id);
        assertThat(json.getString("name")).as("CabinResponse.name").isEqualTo(name);
        assertThat(json.getInt("sleeps")).as("CabinResponse.sleeps").isEqualTo(sleeps);
        assertThat(json.getDouble("nightlyRate")).as("CabinResponse.nightlyRate")
                .isCloseTo(nightlyRate, within(0.001));
    }

    public static void assertBookingBody(Response response, long id, long cabinId, String checkIn,
                                         String checkOut, int guests, String guestName, String phone) {
        assertJsonResponse(response);
        assertMatchesSchema(response, "BookingResponse");
        JsonPath json = response.jsonPath();
        assertThat(json.getLong("id")).as("BookingResponse.id").isEqualTo(id);
        assertThat(json.getLong("cabinId")).as("BookingResponse.cabinId").isEqualTo(cabinId);
        assertThat(json.getString("checkIn")).as("BookingResponse.checkIn").isEqualTo(checkIn);
        assertThat(json.getString("checkOut")).as("BookingResponse.checkOut").isEqualTo(checkOut);
        assertThat(json.getInt("guests")).as("BookingResponse.guests").isEqualTo(guests);
        assertThat(json.getString("guestName")).as("BookingResponse.guestName").isEqualTo(guestName);
        assertThat(json.getString("phone")).as("BookingResponse.phone").isEqualTo(phone);
    }

    public static void assertQuoteBody(Response response, long cabinId, String from, String to, double nightlyRate) {
        assertThat(response.statusCode()).as("HTTP status (body: %s)", response.asString()).isEqualTo(200);
        assertJsonResponse(response);
        assertMatchesSchema(response, "PriceQuoteResponse");
        JsonPath json = response.jsonPath();
        int nights = (int) ChronoUnit.DAYS.between(LocalDate.parse(from), LocalDate.parse(to));
        assertThat(json.getLong("cabinId")).as("PriceQuoteResponse.cabinId").isEqualTo(cabinId);
        assertThat(json.getString("from")).as("PriceQuoteResponse.from").isEqualTo(from);
        assertThat(json.getString("to")).as("PriceQuoteResponse.to").isEqualTo(to);
        assertThat(json.getInt("nights")).as("PriceQuoteResponse.nights").isEqualTo(nights);
        assertThat(json.getDouble("total")).as("PriceQuoteResponse.total")
                .isCloseTo(nightlyRate * nights, within(0.001));

        List<Map<String, Object>> rates = json.getList("nightlyRates");
        assertThat(rates).as("PriceQuoteResponse.nightlyRates size").hasSize(nights);
        LocalDate start = LocalDate.parse(from);
        for (int i = 0; i < nights; i++) {
            Map<String, Object> night = rates.get(i);
            assertThat(night.get("date"))
                    .as("nightlyRates[%d].date", i)
                    .isEqualTo(start.plusDays(i).toString());
            assertThat(((Number) night.get("rate")).doubleValue())
                    .as("nightlyRates[%d].rate", i)
                    .isCloseTo(nightlyRate, within(0.001));
        }
    }

    /** Asserts a 200 history response with the given event types in append order. */
    public static JsonPath assertHistory(Response response, long bookingId, String... expectedTypes) {
        assertThat(response.statusCode()).as("HTTP status (body: %s)", response.asString()).isEqualTo(200);
        assertJsonResponse(response);
        assertMatchesSchema(response, "BookingHistoryResponseList");
        JsonPath json = response.jsonPath();
        List<Map<String, Object>> events = json.getList("$");
        assertThat(events).as("history event count").hasSize(expectedTypes.length);
        long previousEventId = Long.MIN_VALUE;
        for (int i = 0; i < expectedTypes.length; i++) {
            Map<String, Object> event = events.get(i);
            long eventId = ((Number) event.get("eventId")).longValue();
            assertThat(eventId).as("eventId should increase in append order").isGreaterThan(previousEventId);
            previousEventId = eventId;
            assertThat(((Number) event.get("bookingId")).longValue())
                    .as("history[%d].bookingId", i).isEqualTo(bookingId);
            assertThat(event.get("type")).as("history[%d].type", i).isEqualTo(expectedTypes[i]);
            assertThat(event.get("occurredAt")).as("history[%d].occurredAt", i).isNotNull();
            Instant.parse(event.get("occurredAt").toString());
            assertThat(event.get("booking")).as("history[%d].booking snapshot", i).isNotNull();
        }
        return json;
    }
}
