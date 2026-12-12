package com.shvmpk.retrybox.platform;

import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * Small validation helpers for handler payloads. Payload validation failures are classified as
 * permanent so malformed jobs do not consume the retry budget.
 */
public final class JsonPayloads {

    private JsonPayloads() {}

    public static JsonNode requireObject(JsonNode payload) {
        if (payload == null || !payload.isObject()) {
            throw new IllegalArgumentException("Job payload must be a JSON object");
        }
        return payload;
    }

    public static String requireText(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        if (value == null || !value.isString() || value.asString().isBlank()) {
            throw new IllegalArgumentException(
                    "Payload field '" + field + "' is required and must be a non-empty string");
        }
        return value.asString().trim();
    }

    public static Optional<String> optionalText(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        if (value == null || value.isNull()) {
            return Optional.empty();
        }
        if (!value.isString()) {
            throw new IllegalArgumentException("Payload field '" + field + "' must be a string");
        }
        return value.asString().isBlank()
                ? Optional.empty()
                : Optional.of(value.asString().trim());
    }

    public static String optionalText(JsonNode payload, String field, String defaultValue) {
        return optionalText(payload, field).orElse(defaultValue);
    }

    public static String requireOneOf(JsonNode payload, String field, Set<String> allowed) {
        String value = requireText(payload, field).toUpperCase();
        if (!allowed.contains(value)) {
            throw new IllegalArgumentException("Payload field '" + field + "' must be one of " + allowed);
        }
        return value;
    }
}
