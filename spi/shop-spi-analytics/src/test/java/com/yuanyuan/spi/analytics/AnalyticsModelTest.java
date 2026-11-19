package com.yuanyuan.spi.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.SpiContract;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AnalyticsModelTest {

    static final String ID = UUID.randomUUID().toString();

    @Test
    void contractIsAnnotated() {
        SpiContract spec = AnalyticsSinkProvider.class.getAnnotation(SpiContract.class);
        assertThat(spec.capability()).isEqualTo("analytics");
        assertThat(spec.version()).isEqualTo("1.0");
    }

    @Test
    void eventValidatesIdNameAndDistinctId() {
        assertThatThrownBy(() -> new AnalyticsEvent("x", "order_paid", "u_1", Instant.EPOCH, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AnalyticsEvent(ID, "Order Paid", "u_1", Instant.EPOCH, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AnalyticsEvent(ID, "order_paid", "jane@example.com", Instant.EPOCH, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new AnalyticsEvent(ID, AnalyticsEvent.IDENTIFY, "u_1", Instant.EPOCH, Map.of()).name())
                .isEqualTo("$identify");
    }

    @Test
    void propertiesKeepScalarsDropNullsAndRejectNested() {
        Map<String, Object> props = new HashMap<>();
        props.put("amount", 12.5);
        props.put("logged_in", true);
        props.put("state", "CA");
        props.put("empty", null);
        AnalyticsEvent e = new AnalyticsEvent(ID, "checkout_started", "u_1", Instant.EPOCH, props);
        assertThat(e.properties()).containsOnlyKeys("amount", "logged_in", "state");
        assertThatThrownBy(() -> new AnalyticsEvent(ID, "x_y", "u_1", Instant.EPOCH, Map.of("m", Map.of())))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void toStringHidesValuesAndDistinctId() {
        AnalyticsEvent e =
                new AnalyticsEvent(ID, "shipping_info_added", "anon123456789012", Instant.EPOCH, Map.of("state", "NV"));
        assertThat(e.toString())
                .doesNotContain("NV")
                .doesNotContain("anon123456789012")
                .contains("state");
    }

    @Test
    void funnelQueryValidatesSteps() {
        assertThatThrownBy(() -> new FunnelQuery(List.of("a"), LocalDate.EPOCH, LocalDate.EPOCH, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FunnelQuery(List.of("a", "b"), LocalDate.EPOCH.plusDays(1), LocalDate.EPOCH, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new FunnelQuery(List.of("a", "b"), LocalDate.EPOCH, LocalDate.EPOCH, " ").timezone())
                .isEqualTo("UTC");
    }

    @Test
    void rejectedCopiesIds() {
        CaptureOutcome.Rejected r = new CaptureOutcome.Rejected(List.of(ID), null);
        assertThat(r.reason()).isEmpty();
        assertThat(r.eventIds()).containsExactly(ID);
    }
}
