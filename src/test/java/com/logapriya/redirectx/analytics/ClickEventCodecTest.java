package com.logapriya.redirectx.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

class ClickEventCodecTest {

    private final ClickEventCodec codec = new ClickEventCodec(new ObjectMapper().registerModule(new JavaTimeModule()));

    @Test
    void roundTrips() {
        var e = new ClickEvent(1, UUID.randomUUID(), 7, Instant.parse("2026-12-21T10:15:00Z"), "google.com", "mobile", "k");
        assertThat(codec.decode(codec.encode(e))).isEqualTo(e);
    }

    @Test
    void rejectsPoisonMessages() {
        assertThatThrownBy(() -> codec.decode("{not json")).isInstanceOf(InvalidEventException.class);
        assertThatThrownBy(() -> codec.decode("""
                {"schemaVersion":2,"eventId":"%s","linkId":1,"occurredAt":"2026-12-21T10:15:00Z","deviceCategory":"mobile","visitorKey":"k"}
                """.formatted(UUID.randomUUID()))).isInstanceOf(InvalidEventException.class);
        assertThatThrownBy(() -> codec.decode("""
                {"schemaVersion":1,"linkId":1,"occurredAt":"2026-12-21T10:15:00Z","deviceCategory":"mobile","visitorKey":"k"}
                """)).isInstanceOf(InvalidEventException.class);
        assertThatThrownBy(() -> codec.decode("""
                {"schemaVersion":1,"eventId":"%s","linkId":1,"occurredAt":"2026-12-21T10:15:00Z","deviceCategory":"toaster","visitorKey":"k"}
                """.formatted(UUID.randomUUID()))).isInstanceOf(InvalidEventException.class);
    }

    @Test
    void outboxBackoffIsExponentialAndCapped() {
        assertThat(OutboxPublisher.backoff(1).toSeconds()).isEqualTo(2);
        assertThat(OutboxPublisher.backoff(3).toSeconds()).isEqualTo(8);
        assertThat(OutboxPublisher.backoff(20).toSeconds()).isEqualTo(300);
        for (int i = 0; i < 200; i++) {
            assertThat(OutboxPublisher.withJitter(java.time.Duration.ofSeconds(10)).toMillis()).isBetween(8000L, 12000L);
        }
    }
}
