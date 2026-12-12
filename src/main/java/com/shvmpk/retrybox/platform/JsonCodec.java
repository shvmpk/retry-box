package com.shvmpk.retrybox.platform;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

@Component
public class JsonCodec {

    private final ObjectMapper objectMapper;

    public JsonCodec(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new IllegalArgumentException("Unable to serialize JSON", exception);
        }
    }

    public JsonNode readTree(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception exception) {
            throw new IllegalArgumentException("Unable to parse JSON payload", exception);
        }
    }

    /**
     * Produces a deterministic representation of a JSON value by ordering object properties
     * lexicographically. Array order is preserved because it is semantically significant.
     */
    public String canonicalJson(JsonNode node) {
        return write(canonicalize(node));
    }

    public String metadata(Map<String, ?> values) {
        return write(values);
    }

    public String requestHash(
            String tenantId,
            String type,
            String canonicalPayload,
            int payloadSchemaVersion,
            int priority,
            int maxAttempts,
            Instant scheduledAt) {
        String canonical = tenantId
                + '\u0000'
                + type
                + '\u0000'
                + canonicalPayload
                + '\u0000'
                + payloadSchemaVersion
                + '\u0000'
                + priority
                + '\u0000'
                + maxAttempts
                + '\u0000'
                + (scheduledAt == null ? "" : scheduledAt.toString());
        return sha256(canonical);
    }

    public String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private JsonNode canonicalize(JsonNode node) {
        if (node.isObject()) {
            ObjectNode sorted = JsonNodeFactory.instance.objectNode();
            node.properties().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> sorted.set(entry.getKey(), canonicalize(entry.getValue())));
            return sorted;
        }
        if (node.isArray()) {
            ArrayNode sorted = JsonNodeFactory.instance.arrayNode();
            node.values().forEach(value -> sorted.add(canonicalize(value)));
            return sorted;
        }
        return node;
    }
}
