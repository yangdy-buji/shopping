package com.yuanyuan.analytics.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class ServerEventForwarderTest {

    @Test
    void backoffDoublesUpToAnHour() {
        assertThat(ServerEventForwarder.backoff(0)).isEqualTo(Duration.ofMinutes(1));
        assertThat(ServerEventForwarder.backoff(1)).isEqualTo(Duration.ofMinutes(2));
        assertThat(ServerEventForwarder.backoff(5)).isEqualTo(Duration.ofMinutes(32));
        assertThat(ServerEventForwarder.backoff(6)).isEqualTo(Duration.ofHours(1));
        assertThat(ServerEventForwarder.backoff(40)).isEqualTo(Duration.ofHours(1));
    }

    @Test
    void eventIdIsDeterministicPerSourceAndName() {
        String a = ServerEventService.eventId("evt-1", "order_paid");
        assertThat(ServerEventService.eventId("evt-1", "order_paid")).isEqualTo(a);
        assertThat(ServerEventService.eventId("evt-1", "order_submitted")).isNotEqualTo(a);
        assertThat(java.util.UUID.fromString(a)).isNotNull();
    }
}
