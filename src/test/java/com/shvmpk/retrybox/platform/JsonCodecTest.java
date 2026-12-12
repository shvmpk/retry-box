package com.shvmpk.retrybox.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class JsonCodecTest {

    private final JsonCodec codec = new JsonCodec(new ObjectMapper());

    @Test
    void canonicalJsonSortsObjectKeysRecursivelyButPreservesArrayOrder() {
        String first = "{\"b\":2,\"a\":{\"d\":4,\"c\":[{\"z\":1,\"y\":2},3]}}";
        String second = "{\"a\":{\"c\":[{\"y\":2,\"z\":1},3],\"d\":4},\"b\":2}";

        assertThat(codec.canonicalJson(codec.readTree(first)))
                .isEqualTo(codec.canonicalJson(codec.readTree(second)))
                .isEqualTo("{\"a\":{\"c\":[{\"y\":2,\"z\":1},3],\"d\":4},\"b\":2}");
    }

    @Test
    void requestHashIsStableForEquivalentPayloadsAndSensitiveToMetadata() {
        String payload = codec.canonicalJson(codec.readTree("{\"b\":2,\"a\":1}"));
        String equivalent = codec.canonicalJson(codec.readTree("{\"a\":1,\"b\":2}"));
        Instant scheduledAt = Instant.parse("2026-01-01T00:00:00Z");

        String hash = codec.requestHash("tenant", "EMAIL_NOTIFICATION", payload, 1, 100, 5, scheduledAt);

        assertThat(codec.requestHash("tenant", "EMAIL_NOTIFICATION", equivalent, 1, 100, 5, scheduledAt))
                .isEqualTo(hash);
        assertThat(codec.requestHash("tenant", "EMAIL_NOTIFICATION", equivalent, 1, 100, 5, scheduledAt.plusSeconds(1)))
                .isNotEqualTo(hash);
        assertThat(codec.requestHash("tenant", "EMAIL_NOTIFICATION", equivalent, 2, 100, 5, scheduledAt))
                .isNotEqualTo(hash);
        assertThat(codec.requestHash("other", "EMAIL_NOTIFICATION", equivalent, 1, 100, 5, scheduledAt))
                .isNotEqualTo(hash);
    }

    @Test
    void sha256ProducesLowercaseHex() {
        assertThat(codec.sha256("retrybox"))
                .isEqualTo("d079f1ba36c6ef363c5dd1ee8ce0637ce3ace69075ed525ffb52de17d746dec7");
    }
}
