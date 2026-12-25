package com.kakum.lodge.api.support;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Canonical payload builders for the Kakum Lodge API tests.
 *
 * <p>Bodies are built as JSON strings (not serialised from the application's
 * DTOs) so the suite stays a true black box: it only knows the HTTP contract in
 * {@code openapi.json}. Pass {@code null} for a field to omit it from the JSON
 * object, which is how "missing field" cases are expressed.</p>
 */
public final class TestData {

    public static final String GUEST_NAME = "Ama Mensah";
    public static final String PHONE = "0244000111";

    private TestData() {
    }

    /** A fresh canonical UUIDv4 idempotency key for one logical create attempt. */
    public static String newKey() {
        return UUID.randomUUID().toString();
    }

    /** Canonical reliable-create payload; null values are omitted. */
    public static String reliableBody(String checkIn, String checkOut, Integer guests,
                                      String guestName, String phone) {
        return json(
                "checkIn", checkIn,
                "checkOut", checkOut,
                "guests", guests,
                "guestName", guestName,
                "phone", phone);
    }

    public static String reliableBody(String checkIn, String checkOut, int guests) {
        return reliableBody(checkIn, checkOut, guests, GUEST_NAME, PHONE);
    }

    /** Legacy front-desk booking payload; null values are omitted. */
    public static String legacyBody(Long cabinId, String checkIn, String checkOut, Integer guests,
                                    String guestName, String phone) {
        return json(
                "cabinId", cabinId,
                "checkIn", checkIn,
                "checkOut", checkOut,
                "guests", guests,
                "guestName", guestName,
                "phone", phone);
    }

    public static String cabinBody(String name, Integer sleeps, BigDecimal nightlyRate) {
        return json("name", name, "sleeps", sleeps, "nightlyRate", nightlyRate);
    }

    /**
     * Builds a JSON object from alternating key/value pairs. Strings are quoted
     * and escaped, numbers and booleans are written literally, and entries whose
     * value is {@code null} are omitted.
     */
    public static String json(Object... keyValues) {
        if (keyValues.length % 2 != 0) {
            throw new IllegalArgumentException("json() expects alternating key/value pairs");
        }
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (int i = 0; i < keyValues.length; i += 2) {
            Object value = keyValues[i + 1];
            if (value == null) {
                continue;
            }
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(quote((String) keyValues[i])).append(':');
            if (value instanceof Number || value instanceof Boolean) {
                sb.append(value);
            } else {
                sb.append(quote(value.toString()));
            }
        }
        return sb.append('}').toString();
    }

    public static String quote(String value) {
        return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }
}
